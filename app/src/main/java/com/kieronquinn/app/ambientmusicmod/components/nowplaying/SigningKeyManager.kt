package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import android.util.Base64
import com.kieronquinn.app.ambientmusicmod.repositories.EncryptedSettingsRepository
import com.kieronquinn.app.ambientmusicmod.utils.extensions.randomSecureString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Holds the signing material used for on-device Now Playing builds.
 *
 * Two sources, matching the two build methods:
 *
 *  - **Supplied**: the keystore the user built AMM with, handed over through the file picker.
 *    Only persisted when they ask AMM to remember it.
 *  - **Generated**: a key AMM creates the first time a generated-key build runs. It is kept
 *    for every subsequent build, because `pm install -r` refuses an update signed with a
 *    different key - regenerating would strand the user with an uninstallable update.
 *
 * Either way the bytes live in EncryptedSharedPreferences (AES with the key held in the
 * Android Keystore) and only ever touch disk transiently in shell staging, which is owned by
 * the shell user and not readable by other apps.
 */
class SigningKeyManager(
    private val shellExec: ShellExec,
    private val encryptedSettings: EncryptedSettingsRepository
) {

    /** Everything needed to sign one build. */
    data class KeyMaterial(
        val keystoreBytes: ByteArray,
        val alias: String,
        val storePassword: String,
        val keyPassword: String
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is KeyMaterial) return false
            return keystoreBytes.contentEquals(other.keystoreBytes) &&
                alias == other.alias &&
                storePassword == other.storePassword &&
                keyPassword == other.keyPassword
        }

        override fun hashCode(): Int {
            var result = keystoreBytes.contentHashCode()
            result = 31 * result + alias.hashCode()
            result = 31 * result + storePassword.hashCode()
            result = 31 * result + keyPassword.hashCode()
            return result
        }
    }

    class KeyException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * Returns the key material for a generated-key build, creating the key on first use.
     *
     * @param javaHome path to the staged JDK - keytool lives in its `bin`, and the toolchain
     *   must therefore be provisioned before this is called
     */
    suspend fun getOrCreateGeneratedKey(javaHome: String): KeyMaterial = withContext(Dispatchers.IO) {
        val stored = encryptedSettings.nowPlayingGeneratedKeyStore.get()
        val storedPassword = encryptedSettings.nowPlayingGeneratedKeyPassword.get()
        if (stored.isNotBlank() && storedPassword.isNotBlank()) {
            val bytes = try {
                Base64.decode(stored, Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                throw KeyException("Stored signing key is corrupt", e)
            }
            if (bytes.isNotEmpty()) {
                return@withContext KeyMaterial(bytes, NowPlayingBuildConfig.KEY_ALIAS, storedPassword, storedPassword)
            }
        }

        val password = randomSecureString(KEY_PASSWORD_LENGTH)
        generateKey(javaHome, password)

        val encoded = try {
            val bytes = shellExec.pullBase64(NowPlayingBuildConfig.KEYSTORE_PATH)
            Base64.encodeToString(bytes.toByteArray(Charsets.US_ASCII), Base64.NO_WRAP)
        } catch (e: Exception) {
            throw KeyException("Generated a signing key but could not read it back", e)
        }

        encryptedSettings.nowPlayingGeneratedKeyStore.set(encoded)
        encryptedSettings.nowPlayingGeneratedKeyPassword.set(password)

        val decoded = Base64.decode(encoded, Base64.NO_WRAP)
        KeyMaterial(decoded, NowPlayingBuildConfig.KEY_ALIAS, password, password)
    }

    /**
     * Key material from the user's picker. They supply the alias and passwords, which are
     * only written to encrypted storage when [remember] is set.
     */
    suspend fun useSuppliedKey(
        keystoreBytes: ByteArray,
        alias: String,
        storePassword: String,
        keyPassword: String,
        remember: Boolean
    ): KeyMaterial {
        if (keystoreBytes.isEmpty()) {
            throw KeyException("The selected file is empty")
        }
        if (alias.isBlank()) {
            throw KeyException("A key alias is required")
        }
        if (remember) {
            encryptedSettings.nowPlayingSuppliedKeyStore.set(
                Base64.encodeToString(keystoreBytes, Base64.NO_WRAP)
            )
            encryptedSettings.nowPlayingSuppliedKeyAlias.set(alias)
            encryptedSettings.nowPlayingSuppliedKeyStorePassword.set(storePassword)
            encryptedSettings.nowPlayingSuppliedKeyPassword.set(keyPassword)
            encryptedSettings.nowPlayingRememberSuppliedKey.set(true)
        }
        return KeyMaterial(keystoreBytes, alias.trim(), storePassword, keyPassword)
    }

    /** Rehydrates a remembered supplied key, or null if none was stored. */
    suspend fun getRememberedSuppliedKey(): KeyMaterial? {
        if (!encryptedSettings.nowPlayingRememberSuppliedKey.get()) return null
        val encoded = encryptedSettings.nowPlayingSuppliedKeyStore.get()
        if (encoded.isBlank()) return null
        val bytes = try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty()) return null
        return KeyMaterial(
            bytes,
            encryptedSettings.nowPlayingSuppliedKeyAlias.get(),
            encryptedSettings.nowPlayingSuppliedKeyStorePassword.get(),
            encryptedSettings.nowPlayingSuppliedKeyPassword.get()
        )
    }

    /** Copies the keystore into shell staging so Gradle's signing step can read it. */
    suspend fun stage(key: KeyMaterial, localCacheDir: File): File {
        val local = File(localCacheDir, "build-key.p12")
        local.writeBytes(key.keystoreBytes)
        try {
            shellExec.pushFile(local, NowPlayingBuildConfig.KEYSTORE_PATH)
        } finally {
            local.delete()
        }
        return File(NowPlayingBuildConfig.KEYSTORE_PATH)
    }

    /** Writes the `local.properties` Now Playing's build reads its signing config from. */
    suspend fun writeLocalProperties(
        projectRoot: String,
        key: KeyMaterial,
        localCacheDir: File
    ) {
        val properties = buildString {
            appendLine("sdk.dir=${NowPlayingBuildConfig.SDK_DIR}")
            appendLine("build.tools.version=${NowPlayingBuildConfig.BUILD_TOOLS_VERSION}")
            appendLine("storeFile=${NowPlayingBuildConfig.KEYSTORE_PATH}")
            appendLine("keyAlias=${key.alias}")
            appendLine("storePassword=${key.storePassword}")
            appendLine("keyPassword=${key.keyPassword}")
        }
        val local = File(localCacheDir, "local.properties")
        local.writeText(properties)
        try {
            shellExec.pushFile(local, "$projectRoot/local.properties")
        } finally {
            local.delete()
        }
    }

    private suspend fun generateKey(javaHome: String, password: String) {
        //keytool writes straight to shell storage - the key never has to round-trip through
        //the app until pullBase64 reads it back for persistence
        val command = listOf(
            "$javaHome/bin/keytool",
            "-genkeypair",
            "-keystore", NowPlayingBuildConfig.KEYSTORE_PATH,
            "-storetype", "PKCS12",
            "-alias", NowPlayingBuildConfig.KEY_ALIAS,
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-storepass", password,
            "-keypass", password,
            "-dname", "CN=Ambient Music Mod"
        )
        val result = shellExec.execCapture(command)
        if (!result.isSuccess) {
            throw KeyException(
                "keytool failed (exit ${result.exitCode}): ${result.tail(10)}"
            )
        }
    }

    companion object {
        private const val KEY_PASSWORD_LENGTH = 24
    }
}

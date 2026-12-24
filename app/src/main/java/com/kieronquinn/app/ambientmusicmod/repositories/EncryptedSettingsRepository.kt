package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Context
import com.kieronquinn.app.ambientmusicmod.BuildConfig
import com.kieronquinn.app.ambientmusicmod.repositories.BaseSettingsRepository.AmbientMusicModSetting
import com.kieronquinn.app.ambientmusicmod.utils.extensions.createEncryptedSharedPrefDestructively
import com.kieronquinn.app.ambientmusicmod.utils.extensions.randomSecureString

interface EncryptedSettingsRepository {
    val externalAccessEnabled: AmbientMusicModSetting<Boolean>
    val externalAccessRequireToken: AmbientMusicModSetting<Boolean>
    val externalAccessToken: AmbientMusicModSetting<String>
    val externalAccessToggleEnabled: AmbientMusicModSetting<Boolean>
    val externalAccessRecognitionEnabled: AmbientMusicModSetting<Boolean>

    /**
     * SHA-256 signer fingerprint of the Now Playing AMM last installed, recorded so every
     * subsequent launch can detect a swapped-out package. Trust-on-first-install: set after
     * each successful install, cleared if the user uninstalls Now Playing.
     */
    val nowPlayingRecordedCert: AmbientMusicModSetting<String>

    /** The keystore AMM generated for signing its own Now Playing builds, Base64 encoded. */
    val nowPlayingGeneratedKeyStore: AmbientMusicModSetting<String>

    /**
     * Password for the generated keystore above. The keystore itself only ever exists
     * encrypted inside EncryptedSharedPreferences and transiently in shell staging, so this
     * lives beside it rather than being derived - it must survive restarts or every rebuild
     * would produce a new key and `pm install -r` would refuse the update.
     */
    val nowPlayingGeneratedKeyPassword: AmbientMusicModSetting<String>

    /**
     * True once the user has chosen a locally-built Now Playing. Prevents the launch check
     * from nagging them about a newer *release* - which they deliberately are not using.
     */
    val nowPlayingPreferLocalBuild: AmbientMusicModSetting<Boolean>

    /** Whether the user asked AMM to remember the keystore they picked. */
    val nowPlayingRememberSuppliedKey: AmbientMusicModSetting<Boolean>

    /** The user-picked keystore, Base64 encoded. Only written when the box above is ticked. */
    val nowPlayingSuppliedKeyStore: AmbientMusicModSetting<String>
    val nowPlayingSuppliedKeyAlias: AmbientMusicModSetting<String>
    val nowPlayingSuppliedKeyStorePassword: AmbientMusicModSetting<String>
    val nowPlayingSuppliedKeyPassword: AmbientMusicModSetting<String>
}

class EncryptedSettingsRepositoryImpl(
    context: Context
): BaseSettingsRepositoryImpl(), EncryptedSettingsRepository {

    companion object {
        const val EXTERNAL_ACCESS_TOKEN_LENGTH = 16

        private const val EXTERNAL_ACCESS_ENABLED = "external_access_enabled"
        private const val DEFAULT_EXTERNAL_ACCESS_ENABLED = false

        private const val EXTERNAL_ACCESS_REQUIRE_TOKEN = "external_access_require_token"
        private const val DEFAULT_EXTERNAL_ACCESS_REQUIRE_TOKEN = true

        private const val EXTERNAL_ACCESS_TOKEN = "external_access_token"
        private val DEFAULT_EXTERNAL_ACCESS_TOKEN = randomSecureString(EXTERNAL_ACCESS_TOKEN_LENGTH)

        private const val EXTERNAL_ACCESS_TOGGLE_ENABLED = "external_access_toggle_enabled"
        private const val DEFAULT_EXTERNAL_ACCESS_TOGGLE_ENABLED = true

        private const val EXTERNAL_ACCESS_RECOGNITION_ENABLED = "external_access_recognition_enabled"
        private const val DEFAULT_ACCESS_EXTERNAL_RECOGNITION_ENABLED = true

        private const val NOW_PLAYING_RECORDED_CERT = "now_playing_recorded_cert"
        private const val NOW_PLAYING_GENERATED_KEYSTORE = "now_playing_generated_keystore"
        private const val NOW_PLAYING_GENERATED_KEY_PASSWORD = "now_playing_generated_key_password"
        private const val NOW_PLAYING_PREFER_LOCAL_BUILD = "now_playing_prefer_local_build"
        private const val NOW_PLAYING_REMEMBER_SUPPLIED_KEY = "now_playing_remember_supplied_key"
        private const val NOW_PLAYING_SUPPLIED_KEYSTORE = "now_playing_supplied_keystore"
        private const val NOW_PLAYING_SUPPLIED_KEY_ALIAS = "now_playing_supplied_key_alias"
        private const val NOW_PLAYING_SUPPLIED_KEY_STORE_PASSWORD = "now_playing_supplied_key_store_password"
        private const val NOW_PLAYING_SUPPLIED_KEY_PASSWORD = "now_playing_supplied_key_password"
    }

    override val sharedPreferences by lazy {
        context.createEncryptedSharedPrefDestructively(
            "${BuildConfig.APPLICATION_ID}_encrypted_prefs"
        )
    }

    override val externalAccessEnabled =
        boolean(EXTERNAL_ACCESS_ENABLED, DEFAULT_EXTERNAL_ACCESS_ENABLED)

    override val externalAccessRequireToken =
        boolean(EXTERNAL_ACCESS_REQUIRE_TOKEN, DEFAULT_EXTERNAL_ACCESS_REQUIRE_TOKEN)

    override val externalAccessToken =
        string(EXTERNAL_ACCESS_TOKEN, DEFAULT_EXTERNAL_ACCESS_TOKEN)

    override val externalAccessToggleEnabled =
        boolean(EXTERNAL_ACCESS_TOGGLE_ENABLED, DEFAULT_EXTERNAL_ACCESS_TOGGLE_ENABLED)

    override val externalAccessRecognitionEnabled =
        boolean(EXTERNAL_ACCESS_RECOGNITION_ENABLED, DEFAULT_ACCESS_EXTERNAL_RECOGNITION_ENABLED)

    override val nowPlayingRecordedCert = string(NOW_PLAYING_RECORDED_CERT, "")

    override val nowPlayingGeneratedKeyStore = string(NOW_PLAYING_GENERATED_KEYSTORE, "")

    override val nowPlayingGeneratedKeyPassword =
        string(NOW_PLAYING_GENERATED_KEY_PASSWORD, "")

    override val nowPlayingPreferLocalBuild = boolean(NOW_PLAYING_PREFER_LOCAL_BUILD, false)

    override val nowPlayingRememberSuppliedKey = boolean(NOW_PLAYING_REMEMBER_SUPPLIED_KEY, false)

    override val nowPlayingSuppliedKeyStore = string(NOW_PLAYING_SUPPLIED_KEYSTORE, "")

    override val nowPlayingSuppliedKeyAlias = string(NOW_PLAYING_SUPPLIED_KEY_ALIAS, "")

    override val nowPlayingSuppliedKeyStorePassword =
        string(NOW_PLAYING_SUPPLIED_KEY_STORE_PASSWORD, "")

    override val nowPlayingSuppliedKeyPassword = string(NOW_PLAYING_SUPPLIED_KEY_PASSWORD, "")

    init {
        //The default token is generated once per process; persist it on first ever access so
        //it stays stable across restarts even if it was never saved via the settings UI
        //(eg. external access enabled via the exported ENABLE broadcast)
        if(!sharedPreferences.contains(EXTERNAL_ACCESS_TOKEN)) {
            sharedPreferences.edit()
                .putString(EXTERNAL_ACCESS_TOKEN, DEFAULT_EXTERNAL_ACCESS_TOKEN)
                .commit()
        }
    }

}
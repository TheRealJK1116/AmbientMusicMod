package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Fetches and stages everything Gradle needs to compile Now Playing on the device:
 * a Temurin JDK 17 and the Android command line tools.
 *
 * Downloads happen in the app (where progress is easy to report), then each archive is
 * pushed into `/data/local/tmp` over `exec` stdin and unpacked by the shell user - the only
 * identity allowed to both read those paths and exec the binaries inside them.
 *
 * Anything already staged is reused, so a second build costs nothing but the Gradle run.
 */
class BuildToolchain(
    private val shellExec: ShellExec
) {

    class ToolchainException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Resolved paths once [ensure] has completed. */
    data class Toolchain(val javaHome: String, val sdkRoot: String)

    /**
     * Ensures the toolchain is staged and usable, returning its paths.
     *
     * @param cacheDir app-private directory to download archives into before pushing them
     * @param abi primary ABI of this device, used to pick the right JDK build
     * @param onProgress `0.0..1.0` across the whole provisioning step
     * @param onLog human-readable lines for the on-screen build log
     */
    suspend fun ensure(
        cacheDir: File,
        abi: String,
        onProgress: suspend (Double) -> Unit = {},
        onLog: suspend (String) -> Unit = {}
    ): Toolchain = withContext(Dispatchers.IO) {
        onLog("Provisioning build toolchain")

        val javaHome = ensureJdk(cacheDir, abi, onProgress, onLog)
        onLog("Using JDK at $javaHome")
        onProgress(0.6)

        val sdkRoot = ensureSdk(javaHome, cacheDir, onProgress, onLog)
        onLog("Using Android SDK at $sdkRoot")
        onProgress(1.0)

        Toolchain(javaHome, sdkRoot)
    }

    // ------------------------------------------------------------------------- JDK

    private suspend fun ensureJdk(
        cacheDir: File,
        abi: String,
        onProgress: suspend (Double) -> Unit,
        onLog: suspend (String) -> Unit
    ): String {
        existingJdkHome()?.let {
            onLog("JDK already staged, skipping download")
            return it
        }

        val url = NowPlayingBuildConfig.jdkUrl(abi)
        onLog("Downloading JDK 17 for $abi")
        val archive = File(cacheDir, "jdk.tar.gz")
        HttpDownloader.download(url, archive) { progress ->
            onProgress(progress * 0.4)
        }
        onLog("Staging JDK")
        shellExec.pushFile(archive, "$STAGING_ARCHIVE/jdk.tar.gz")
        archive.delete()

        val extract = shellExec.execCapture(
            listOf(
                "sh", "-c",
                "mkdir -p '${NowPlayingBuildConfig.JDK_DIR}' && " +
                    "tar -xzf '$STAGING_ARCHIVE/jdk.tar.gz' -C '${NowPlayingBuildConfig.JDK_DIR}'"
            )
        )
        if (!extract.isSuccess) {
            throw ToolchainException(
                "Unable to unpack the JDK (exit ${extract.exitCode}). " +
                    "Android's tar may be unavailable on this device: ${extract.tail(5)}"
            )
        }

        val home = existingJdkHome()
            ?: throw ToolchainException("JDK unpacked but no bin/java was found")
        val probe = shellExec.execCapture(listOf("$home/bin/java", "-version"))
        if (!probe.isSuccess) {
            throw ToolchainException(
                "The staged JDK will not run on this device: ${probe.tail(5)}"
            )
        }
        return home
    }

    /** Locates an already-unpacked JDK, if there is one. */
    private suspend fun existingJdkHome(): String? {
        val glob = "${NowPlayingBuildConfig.JDK_DIR}/*/bin/java"
        val result = shellExec.execCapture(
            listOf("sh", "-c", "ls -d $glob 2>/dev/null | head -n 1")
        )
        if (!result.isSuccess) return null
        val path = result.output.trim().substringBefore("/bin/java").trim()
        return path.ifBlank { null }
    }

    // ------------------------------------------------------------------------- SDK

    private suspend fun ensureSdk(
        javaHome: String,
        cacheDir: File,
        onProgress: suspend (Double) -> Unit,
        onLog: suspend (String) -> Unit
    ): String {
        val sdkRoot = NowPlayingBuildConfig.SDK_DIR
        if (shellExec.exists(sdkManager(javaHome))) {
            onLog("Android SDK already staged, skipping download")
            acceptLicences(javaHome, onLog)
            return sdkRoot
        }

        onLog("Downloading Android command line tools")
        val archive = File(cacheDir, "cmdline-tools.zip")
        HttpDownloader.download(NowPlayingBuildConfig.cmdlineToolsUrl(), archive) { progress ->
            onProgress(0.6 + progress * 0.15)
        }
        onLog("Staging Android command line tools")
        shellExec.pushFile(archive, "$STAGING_ARCHIVE/cmdline-tools.zip")
        archive.delete()

        //The zip unpacks to a bare `cmdline-tools/` folder, but sdkmanager insists on living
        //in a versioned directory (`cmdline-tools/latest`) to resolve its own root
        val extractDir = "$STAGING_ARCHIVE/cmdline-extract"
        val extract = shellExec.execCapture(
            listOf(
                "sh", "-c",
                "mkdir -p '$extractDir' && cd '$extractDir' && " +
                    "'$javaHome/bin/jar' xf '$STAGING_ARCHIVE/cmdline-tools.zip' && " +
                    "mkdir -p '$sdkRoot/cmdline-tools/latest' && " +
                    "cp -r cmdline-tools/. '$sdkRoot/cmdline-tools/latest/'"
            )
        )
        if (!extract.isSuccess) {
            throw ToolchainException(
                "Unable to unpack the Android SDK tools (exit ${extract.exitCode}): ${extract.tail(5)}"
            )
        }

        onProgress(0.8)
        acceptLicences(javaHome, onLog)

        onLog("Installing SDK packages: ${NowPlayingBuildConfig.SDK_PACKAGES.joinToString()}")
        val install = shellExec.execCapture(
            command = listOf(sdkManager(javaHome)) +
                listOf("--sdk_root=$sdkRoot") +
                NowPlayingBuildConfig.SDK_PACKAGES,
            environment = buildEnvironment(javaHome)
        )
        if (!install.isSuccess) {
            throw ToolchainException(
                "sdkmanager failed (exit ${install.exitCode}): ${install.tail(10)}"
            )
        }
        onProgress(0.95)
        return sdkRoot
    }

    private suspend fun acceptLicences(javaHome: String, onLog: suspend (String) -> Unit) {
        onLog("Accepting Android SDK licences")
        //`yes` is in toybox; piping is the only way to answer sdkmanager's prompts without
        //an interactive stdin
        val result = shellExec.execCapture(
            command = listOf(
                "sh", "-c",
                "yes | '${sdkManager(javaHome)}' --sdk_root='${NowPlayingBuildConfig.SDK_DIR}' --licenses"
            ),
            environment = buildEnvironment(javaHome)
        )
        if (!result.isSuccess) {
            throw ToolchainException(
                "Could not accept the Android SDK licences: ${result.tail(10)}"
            )
        }
    }

    private fun sdkManager(javaHome: String): String =
        "${NowPlayingBuildConfig.SDK_DIR}/cmdline-tools/latest/bin/sdkmanager"

    private fun buildEnvironment(javaHome: String): Map<String, String> =
        NowPlayingBuildConfig.buildEnvironment(javaHome)

    companion object {
        /** Where downloaded archives wait before being pushed into shell storage. */
        private const val STAGING_ARCHIVE = NowPlayingBuildConfig.STAGING_ROOT + "/archive"
    }
}

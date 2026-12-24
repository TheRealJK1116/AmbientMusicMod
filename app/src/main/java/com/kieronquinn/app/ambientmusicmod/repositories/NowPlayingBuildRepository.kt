package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Context
import android.net.Uri
import android.os.Build
import com.kieronquinn.app.ambientmusicmod.PACKAGE_NAME_PAM
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.ArchiveExtractor
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.BuildLogParser
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.BuildToolchain
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.HttpDownloader
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingBuildConfig
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingInstallMethod
import com.kieronquinn.app.ambientmusicmod.repositories.NowPlayingBuildRepository.BuildStep
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingSnapshot
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.ShellExec
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.SigningKeyManager
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.decideNowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.getSignerFingerprint
import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import com.kieronquinn.app.ambientmusicmod.utils.extensions.getPackageInfoCompat
import com.kieronquinn.app.ambientmusicmod.utils.extensions.isAppInstalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Builds and installs Now Playing - the two-scenario install architecture.
 *
 * **Scenario A (prebuilt AMM):** [startReleaseInstall] downloads the newest published
 * Now Playing release and installs it.
 *
 * **Scenario B (self-built AMM):** [startBuild] compiles Now Playing from source on the
 * device, signing with either the keystore the user supplies (the one AMM itself was built
 * with) or a key AMM generated and keeps. After every install the signer fingerprint is
 * recorded so subsequent launches can detect a swapped-out package.
 *
 * The build runs on an internal scope rather than the caller's, so rotating the screen or
 * leaving the build screen does not kill a run that may take several minutes.
 */
interface NowPlayingBuildRepository {

    val state: StateFlow<State>
    val log: Flow<String>

    /** Scenario A - download and install the prebuilt release. */
    fun startReleaseInstall()

    /**
     * Scenario B - compile from source.
     * [suppliedKey] is required for [NowPlayingInstallMethod.SUPPLIED_KEY].
     */
    fun startBuild(method: NowPlayingInstallMethod, suppliedKey: SuppliedKey? = null)

    fun cancel()

    /** Returns to [State.Idle], clearing a failure so the user can pick another method. */
    fun reset()

    /** Everything the launch-time check needs to decide whether Now Playing needs attention. */
    suspend fun snapshot(): NowPlayingSnapshot

    /** The launch-time decision derived from [snapshot]. */
    suspend fun requirement(): NowPlayingRequirement

    /** Records the installed Now Playing signer as the one AMM vouches for. */
    suspend fun recordInstalledCert()

    /** Removes the installed Now Playing - the escape hatch for signature conflicts. */
    suspend fun uninstallNowPlaying()

    /**
     * Whether the user has already supplied `base.apk`. It cannot be downloaded - see
     * [NowPlayingBuildConfig.BASE_APK_URL] - so a local build needs it picked once and
     * cached in app-private storage.
     */
    fun hasBaseApk(): Boolean

    /**
     * Copies the `base.apk` the user chose into app-private storage so later builds reuse
     * it. Throws if the file cannot be read or is not an APK.
     */
    suspend fun storeBaseApk(source: Uri)

    /** Puts the pipeline into [State.Failed] outside a run, e.g. after a bad file pick. */
    fun reportFailure(step: BuildStep, message: String)

    /** Keystore handed over by the user through the picker. */
    data class SuppliedKey(
        val keystoreBytes: ByteArray,
        val alias: String,
        val storePassword: String,
        val keyPassword: String,
        val remember: Boolean
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SuppliedKey) return false
            return keystoreBytes.contentEquals(other.keystoreBytes) && alias == other.alias &&
                storePassword == other.storePassword && keyPassword == other.keyPassword &&
                remember == other.remember
        }

        override fun hashCode(): Int {
            var result = keystoreBytes.contentHashCode()
            result = 31 * result + alias.hashCode()
            result = 31 * result + storePassword.hashCode()
            result = 31 * result + keyPassword.hashCode()
            result = 31 * result + remember.hashCode()
            return result
        }
    }

    /** Coarse stages of the pipeline, in order. The UI maps these to labels. */
    enum class BuildStep {
        PRECHECK,
        FETCH_SOURCE,
        FETCH_BUILD_INPUTS,
        PROVISION_TOOLCHAIN,
        PREPARE_SIGNING_KEY,
        WRITE_CONFIG,
        COMPILE,
        INSTALL,
        VERIFY
    }

    sealed class State {
        object Idle : State()
        data class Running(
            val step: BuildStep,
            val progress: Double,
            val message: String
        ) : State()

        data class Failed(
            val step: BuildStep,
            val message: String
        ) : State()

        object Installed : State()
    }

    companion object {
        /** Progress windows per step - keeps one monotonic bar across a long pipeline. */
        private val WINDOWS = mapOf(
            BuildStep.PRECHECK to (0.00 to 0.02),
            BuildStep.FETCH_SOURCE to (0.02 to 0.12),
            BuildStep.FETCH_BUILD_INPUTS to (0.12 to 0.25),
            BuildStep.PROVISION_TOOLCHAIN to (0.25 to 0.65),
            BuildStep.PREPARE_SIGNING_KEY to (0.65 to 0.68),
            BuildStep.WRITE_CONFIG to (0.68 to 0.70),
            BuildStep.COMPILE to (0.70 to 0.92),
            BuildStep.INSTALL to (0.92 to 0.98),
            BuildStep.VERIFY to (0.98 to 1.00)
        )

        fun overallProgress(step: BuildStep, local: Double): Double {
            val window = WINDOWS[step] ?: return local.coerceIn(0.0, 1.0)
            val (start, end) = window
            return (start + (end - start) * local.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        }
    }
}

class NowPlayingBuildRepositoryImpl(
    private val context: Context,
    private val shizukuServiceRepository: ShizukuServiceRepository,
    private val updatesRepository: UpdatesRepository,
    private val encryptedSettings: EncryptedSettingsRepository
) : NowPlayingBuildRepository {

    private val packageManager = context.packageManager
    private val shellExec = ShellExec(shizukuServiceRepository)
    private val signingKeyManager = SigningKeyManager(shellExec, encryptedSettings)
    private val toolchain = BuildToolchain(shellExec)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val _state = MutableStateFlow<NowPlayingBuildRepository.State>(NowPlayingBuildRepository.State.Idle)
    override val state: StateFlow<NowPlayingBuildRepository.State> = _state.asStateFlow()

    private val _log = MutableSharedFlow<String>(
        replay = LOG_REPLAY,
        extraBufferCapacity = LOG_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val log: Flow<String> = _log

    private val cacheDir = File(context.cacheDir, "nowplaying-build").apply { mkdirs() }

    /**
     * Where the user-supplied `base.apk` lives. App-private **files** rather than cache:
     * the system may clear the cache at any time and losing a 127 MB file the user fetched
     * by hand would be a poor experience.
     */
    private val baseApkFile = File(context.filesDir, "nowplaying/${NowPlayingBuildConfig.ASSET_BASE_APK}")

    // ------------------------------------------------------------------- launch check

    override suspend fun snapshot(): NowPlayingSnapshot = withContext(Dispatchers.IO) {
        val installed = packageManager.isAppInstalled(PACKAGE_NAME_PAM)
        val installedVersion = if (installed) {
            try {
                packageManager.getPackageInfoCompat(PACKAGE_NAME_PAM).versionName
            } catch (e: Exception) {
                null
            }
        } else null

        val latestRelease = try {
            updatesRepository.getLatestRelease()?.tag
        } catch (e: Exception) {
            null
        }

        NowPlayingSnapshot(
            installed = installed,
            installedVersion = installedVersion,
            installedCertFingerprint = if (installed) {
                packageManager.getSignerFingerprint(PACKAGE_NAME_PAM)
            } else null,
            recordedCertFingerprint = encryptedSettings.nowPlayingRecordedCert.get().ifBlank { null },
            latestReleaseVersion = latestRelease,
            preferLocalBuild = encryptedSettings.nowPlayingPreferLocalBuild.get()
        )
    }

    override suspend fun requirement(): NowPlayingRequirement =
        decideNowPlayingRequirement(snapshot())

    override suspend fun recordInstalledCert() = withContext(Dispatchers.IO) {
        val fingerprint = packageManager.getSignerFingerprint(PACKAGE_NAME_PAM) ?: return@withContext
        encryptedSettings.nowPlayingRecordedCert.set(fingerprint)
    }

    override suspend fun uninstallNowPlaying() = withContext(Dispatchers.IO) {
        shellExec.execCapture(listOf("pm", "uninstall", PACKAGE_NAME_PAM))
        encryptedSettings.nowPlayingRecordedCert.set("")
        Unit
    }

    // --------------------------------------------------------------------- public API

    override fun startReleaseInstall() {
        launchPipeline { releaseInstall() }
    }

    override fun startBuild(
        method: NowPlayingInstallMethod,
        suppliedKey: NowPlayingBuildRepository.SuppliedKey?
    ) {
        launchPipeline {
            if (method == NowPlayingInstallMethod.RELEASE) {
                releaseInstall()
            } else {
                localBuild(method, suppliedKey)
            }
        }
    }

    override fun hasBaseApk(): Boolean =
        baseApkFile.exists() && baseApkFile.length() > 0L

    override suspend fun storeBaseApk(source: Uri) = withContext(Dispatchers.IO) {
        val parent = baseApkFile.parentFile ?: throw IOException("No storage available")
        parent.mkdirs()
        val staging = File(parent, "${NowPlayingBuildConfig.ASSET_BASE_APK}.tmp")
        try {
            val written = context.contentResolver.openInputStream(source)?.use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("Could not read the selected file")
            if (written == 0L) throw IOException("The selected file is empty")
            //APKs are ZIPs - this is what catches someone handing over the APKMirror HTML
            //page they saved instead of the APK itself
            val isZip = staging.inputStream().use { input ->
                val magic = ByteArray(2)
                input.read(magic) == 2 &&
                    magic[0] == 'P'.code.toByte() &&
                    magic[1] == 'K'.code.toByte()
            }
            if (!isZip) throw IOException("That file is not an APK")
            if (!staging.renameTo(baseApkFile)) {
                staging.copyTo(baseApkFile, overwrite = true)
                staging.delete()
            }
        } catch (e: Exception) {
            staging.delete()
            throw e
        }
    }

    override fun reportFailure(step: NowPlayingBuildRepository.BuildStep, message: String) {
        _state.value = NowPlayingBuildRepository.State.Failed(step, message)
    }

    override fun cancel() {
        job?.cancel()
    }

    override fun reset() {
        job?.cancel()
        _state.value = NowPlayingBuildRepository.State.Idle
    }

    // ------------------------------------------------------------------- scenario A

    private suspend fun Pipeline.releaseInstall() {
        begin(BuildStep.PRECHECK, "Checking prerequisites")
        assertShizukuReady()

        begin(BuildStep.FETCH_SOURCE, "Fetching the latest Now Playing release")
        val release = updatesRepository.getLatestRelease()
            ?: throw PipelineException("No Now Playing release is published yet")
        val asset = release.requireApkAsset()

        val apk = File(cacheDir, "nowplaying-release.apk")
        HttpDownloader.download(asset.downloadUrl!!, apk) { fraction ->
            progress(BuildStep.FETCH_SOURCE, fraction, "Downloading ${asset.fileName}")
        }
        log("Downloaded ${asset.fileName}")

        installRemoteApk(localFile = apk)
        apk.delete()

        finishInstall(expectedAmrCert = false, preferLocalBuild = false)
    }

    // ------------------------------------------------------------------- scenario B

    private suspend fun Pipeline.localBuild(
        method: NowPlayingInstallMethod,
        suppliedKey: NowPlayingBuildRepository.SuppliedKey?
    ) {
        begin(BuildStep.PRECHECK, "Checking prerequisites")
        assertShizukuReady()
        assertBuildAbiSupported()

        val toolchain = provisionToolchain()

        val key = when (method) {
            NowPlayingInstallMethod.SUPPLIED_KEY -> {
                val supplied = suppliedKey
                    ?: throw PipelineException(
                        "Choose the keystore AMM was built with before starting the build"
                    )
                begin(BuildStep.PREPARE_SIGNING_KEY, "Using your keystore")
                signingKeyManager.useSuppliedKey(
                    keystoreBytes = supplied.keystoreBytes,
                    alias = supplied.alias,
                    storePassword = supplied.storePassword,
                    keyPassword = supplied.keyPassword,
                    remember = supplied.remember
                )
            }
            NowPlayingInstallMethod.GENERATED_KEY -> {
                begin(BuildStep.PREPARE_SIGNING_KEY, "Generating a signing key")
                signingKeyManager.getOrCreateGeneratedKey(toolchain.javaHome)
                    .also { log("Signing key ready (alias ${it.alias})") }
            }
            NowPlayingInstallMethod.RELEASE -> throw PipelineException("Not a build method")
        }

        signingKeyManager.stage(key, cacheDir)
        log("Signing key staged")

        val projectRoot = fetchSource()
        fetchBuildInputs(projectRoot)

        begin(BuildStep.WRITE_CONFIG, "Writing build configuration")
        signingKeyManager.writeLocalProperties(projectRoot, key, cacheDir)

        compile(projectRoot, toolchain.javaHome)

        installRemoteApk(localFile = null, remotePath = "$projectRoot/${NowPlayingBuildConfig.OUTPUT_APK_RELATIVE}")

        finishInstall(
            expectedAmrCert = method == NowPlayingInstallMethod.SUPPLIED_KEY,
            preferLocalBuild = true
        )
    }

    // ---------------------------------------------------------------------- steps

    private suspend fun Pipeline.provisionToolchain(): BuildToolchain.Toolchain {
        begin(BuildStep.PROVISION_TOOLCHAIN, "Provisioning the build toolchain")
        return toolchain.ensure(
            cacheDir = cacheDir,
            abi = primaryAbi(),
            onProgress = { fraction ->
                progress(BuildStep.PROVISION_TOOLCHAIN, fraction * 0.9, "Provisioning toolchain")
            },
            onLog = { line -> log(line) }
        )
    }

    private suspend fun Pipeline.fetchSource(): String {
        begin(BuildStep.FETCH_SOURCE, "Downloading Now Playing source")
        val archive = File(cacheDir, "nowplaying-source.zip")
        HttpDownloader.download(NowPlayingBuildConfig.sourceArchiveUrl(), archive) { fraction ->
            progress(BuildStep.FETCH_SOURCE, fraction * 0.3, "Downloading source")
        }

        log("Extracting source")
        val destination = File(cacheDir, "source-extracted").apply {
            deleteRecursively()
            mkdirs()
        }
        //extract() strips GitHub's single wrapper folder and returns the project root
        val extracted = archive.inputStream().use { input ->
            ArchiveExtractor.extract(input, destination)
        }
        archive.delete()

        val files = extracted.walkTopDown().filter { it.isFile }.toList()
        if (files.isEmpty()) {
            throw PipelineException("The source archive was empty")
        }
        if (!File(extracted, "gradlew").exists()) {
            throw PipelineException(
                "The staged source has no gradlew - NowPlaying's layout may have changed"
            )
        }

        log("Staging ${files.size} files")
        shellExec.execCapture(
            listOf(
                "sh", "-c",
                "rm -rf '${NowPlayingBuildConfig.SOURCE_DIR}' && mkdir -p '${NowPlayingBuildConfig.SOURCE_DIR}'"
            )
        )
        files.forEachIndexed { index, file ->
            val relative = file.relativeTo(extracted).path.replace('\\', '/')
            shellExec.pushFile(file, "${NowPlayingBuildConfig.SOURCE_DIR}/$relative")
            if (index % 25 == 0) {
                progress(
                    BuildStep.FETCH_SOURCE,
                    0.3 + 0.7 * (index.toDouble() / files.size),
                    "Staging source (${index + 1}/${files.size})"
                )
            }
        }

        //Everything was staged relative to the stripped project root, so the staged directory
        //is itself the project root
        return NowPlayingBuildConfig.SOURCE_DIR
    }

    private suspend fun Pipeline.fetchBuildInputs(projectRoot: String) {
        begin(BuildStep.FETCH_BUILD_INPUTS, "Fetching build inputs")

        //base.apk is the one input AMM cannot fetch for the user - APKMirror will not serve
        //it to a downloader - so it has to have been picked already. Checked here as well as
        //in the UI so a run started some other way still fails with something readable.
        val base = baseApkFile
        if (!base.exists() || base.length() == 0L) {
            throw PipelineException(
                "${NowPlayingBuildConfig.ASSET_BASE_APK} has not been supplied yet. " +
                    "Pick the pinned Android System Intelligence build once and Ambient " +
                    "Music Mod will keep it for later builds."
            )
        }

        val release = try {
            updatesRepository.getReleaseByTag(NowPlayingBuildConfig.BUILD_INPUTS_TAG)
        } catch (e: Exception) {
            null
        } ?: throw PipelineException(
            "No '${NowPlayingBuildConfig.BUILD_INPUTS_TAG}' release found in " +
                "${NowPlayingBuildConfig.NOW_PLAYING_OWNER}/${NowPlayingBuildConfig.NOW_PLAYING_REPOSITORY}. " +
                "It must publish ${NowPlayingBuildConfig.ASSET_APKTOOL} before a local build can run."
        )

        pushInput(release, NowPlayingBuildConfig.ASSET_APKTOOL, "$projectRoot/tools/apktool.jar")

        log("Staging ${NowPlayingBuildConfig.ASSET_BASE_APK}")
        progress(BuildStep.FETCH_BUILD_INPUTS, 1.0, "Staging ${NowPlayingBuildConfig.ASSET_BASE_APK}")
        shellExec.pushFile(base, "$projectRoot/${NowPlayingBuildConfig.ASSET_BASE_APK}")
        log("Staged ${NowPlayingBuildConfig.ASSET_BASE_APK}")
    }

    private suspend fun Pipeline.pushInput(
        release: GitHubRelease,
        assetName: String,
        remotePath: String
    ) {
        val asset = release.assets?.firstOrNull { it.fileName == assetName }
            ?: throw PipelineException(
                "The '${NowPlayingBuildConfig.BUILD_INPUTS_TAG}' release is missing $assetName"
            )
        val url = asset.downloadUrl
            ?: throw PipelineException("The $assetName asset has no download URL")
        log("Downloading $assetName")
        val local = File(cacheDir, assetName)
        HttpDownloader.download(url, local) { fraction ->
            progress(BuildStep.FETCH_BUILD_INPUTS, fraction, "Downloading $assetName")
        }
        shellExec.pushFile(local, remotePath)
        local.delete()
        log("Staged $assetName")
    }

    private suspend fun Pipeline.compile(projectRoot: String, javaHome: String) {
        begin(BuildStep.COMPILE, "Compiling Now Playing")
        val parser = BuildLogParser()
        var exitCode = -1

        val command = listOf(
            "sh", "-c",
            "cd \"$projectRoot\" && sh gradlew ${NowPlayingBuildConfig.GRADLE_TASK} --no-daemon --stacktrace"
        )

        shellExec.exec(
            command = command,
            workingDirectory = File(projectRoot),
            environment = NowPlayingBuildConfig.buildEnvironment(javaHome)
        ).collect { event ->
            when (event) {
                is ShellExec.ShellEvent.Line -> {
                    log(event.text)
                    parser.parse(event.text)
                    progress(BuildStep.COMPILE, parser.progress, null)
                }
                is ShellExec.ShellEvent.Exit -> exitCode = event.exitCode
            }
        }

        if (exitCode != 0 || parser.failed) {
            throw PipelineException(
                "Gradle exited with code $exitCode. See the log above for the first error."
            )
        }

        val output = File(projectRoot, NowPlayingBuildConfig.OUTPUT_APK_RELATIVE)
        if (!shellExec.exists(output.path)) {
            throw PipelineException(
                "Build reported success but ${NowPlayingBuildConfig.OUTPUT_APK_RELATIVE} was not produced"
            )
        }
        log("Build successful")
    }

    /**
     * Gets an APK into install position and runs `pm install`.
     *
     * @param localFile app-side file to push, or null when the APK already lives in shell storage
     */
    private suspend fun Pipeline.installRemoteApk(
        localFile: File?,
        remotePath: String = NowPlayingBuildConfig.STAGED_APK_PATH
    ) {
        begin(BuildStep.INSTALL, "Installing Now Playing")
        val target = if (localFile != null) {
            shellExec.pushFile(localFile, NowPlayingBuildConfig.STAGED_APK_PATH)
            NowPlayingBuildConfig.STAGED_APK_PATH
        } else {
            remotePath
        }

        val result = shellExec.execCapture(listOf("pm", "install", "-r", target))
        val output = result.output
        if (!result.isSuccess || !output.contains("Success", ignoreCase = true)) {
            val incompatible = output.contains("INCOMPATIBLE", ignoreCase = true)
            throw PipelineException(
                if (incompatible) {
                    "Now Playing is installed with a different signature. Uninstall it first " +
                        "(this clears its history and settings), then build again."
                } else {
                    "pm install failed (exit ${result.exitCode}): ${result.tail(8)}"
                }
            )
        }
        log("Installed")
    }

    private suspend fun Pipeline.finishInstall(expectedAmrCert: Boolean, preferLocalBuild: Boolean) {
        begin(BuildStep.VERIFY, "Verifying the install")
        val fingerprint = packageManager.getSignerFingerprint(PACKAGE_NAME_PAM)
            ?: throw PipelineException("Now Playing installed but its signature could not be read")

        if (expectedAmrCert) {
            //The user supplied AMM's own keystore, so the two must now match exactly
            val ammFingerprint = packageManager.getSignerFingerprint(context.packageName)
            if (ammFingerprint != null && !ammFingerprint.equals(fingerprint, ignoreCase = true)) {
                throw PipelineException(
                    "The keystore you chose does not match the key AMM itself is signed with. " +
                        "Pick the same keystore you used to build Ambient Music Mod."
                )
            }
        }

        encryptedSettings.nowPlayingRecordedCert.set(fingerprint)
        encryptedSettings.nowPlayingPreferLocalBuild.set(preferLocalBuild)
        log("Verified signer $fingerprint")
    }

    // -------------------------------------------------------------------- helpers

    private suspend fun Pipeline.assertShizukuReady() {
        val ready = try {
            shizukuServiceRepository.assertReady()
        } catch (e: Exception) {
            false
        }
        if (!ready) {
            throw PipelineException(
                "Shizuku is not available. Start Shizuku and grant AMM permission, then try again."
            )
        }
    }

    private suspend fun Pipeline.assertBuildAbiSupported() {
        val abi = primaryAbi()
        if (abi !in NowPlayingBuildConfig.SUPPORTED_BUILD_ABIS) {
            log(
                "Warning: native libraries are only bundled for " +
                    "${NowPlayingBuildConfig.SUPPORTED_BUILD_ABIS.joinToString()}, " +
                    "this device reports $abi. The built APK may not run."
            )
        }
    }

    private fun primaryAbi(): String = Build.SUPPORTED_ABIS.firstOrNull() ?: Build.CPU_ABI

    private fun GitHubRelease.requireApkAsset(): GitHubRelease.Asset {
        val asset = assets?.firstOrNull {
            it.contentType == NowPlayingBuildConfig.APK_CONTENT_TYPE
        } ?: throw PipelineException(
            "The latest Now Playing release has no APK asset with content type " +
                "${NowPlayingBuildConfig.APK_CONTENT_TYPE}"
        )
        if (asset.downloadUrl.isNullOrBlank()) {
            throw PipelineException("The release APK asset has no download URL")
        }
        return asset
    }

    // ------------------------------------------------------------------ pipeline

    private class PipelineException(message: String) : IOException(message)

    /** Receiver for the step helpers - keeps the current step and progress in one place. */
    private inner class Pipeline {
        var step: NowPlayingBuildRepository.BuildStep = NowPlayingBuildRepository.BuildStep.PRECHECK
            private set

        suspend fun begin(step: NowPlayingBuildRepository.BuildStep, message: String) {
            this.step = step
            _log.emit(message)
            _state.value = NowPlayingBuildRepository.State.Running(
                step, overall(step, 0.0), message
            )
        }

        suspend fun progress(
            step: NowPlayingBuildRepository.BuildStep,
            local: Double,
            message: String?
        ) {
            this.step = step
            if (message != null) _log.emit(message)
            val previous = (_state.value as? NowPlayingBuildRepository.State.Running)?.progress ?: 0.0
            val overall = maxOf(previous, overall(step, local))
            val currentMessage = message
                ?: (_state.value as? NowPlayingBuildRepository.State.Running)?.message
                ?: ""
            _state.value = NowPlayingBuildRepository.State.Running(step, overall, currentMessage)
        }

        suspend fun log(message: String) {
            _log.emit(message)
        }

        private fun overall(step: NowPlayingBuildRepository.BuildStep, local: Double) =
            NowPlayingBuildRepository.overallProgress(step, local)
    }

    /**
     * Runs [block] on the repository's own scope, translating exceptions into
     * [NowPlayingBuildRepository.State.Failed] so the UI always has something to show.
     */
    private fun launchPipeline(block: suspend Pipeline.() -> Unit) {
        job?.cancel()
        val pipeline = Pipeline()
        job = scope.launch {
            _state.value = NowPlayingBuildRepository.State.Running(
                NowPlayingBuildRepository.BuildStep.PRECHECK, 0.0, "Starting"
            )
            try {
                pipeline.block()
                _state.value = NowPlayingBuildRepository.State.Installed
            } catch (e: CancellationException) {
                _log.emit("Cancelled")
                _state.value = NowPlayingBuildRepository.State.Idle
                throw e
            } catch (e: Exception) {
                val message = e.message ?: e.javaClass.simpleName
                _log.emit("Error: $message")
                _state.value = NowPlayingBuildRepository.State.Failed(pipeline.step, message)
            }
        }
    }

    companion object {
        private const val LOG_REPLAY = 1000
        private const val LOG_BUFFER = 500
    }
}

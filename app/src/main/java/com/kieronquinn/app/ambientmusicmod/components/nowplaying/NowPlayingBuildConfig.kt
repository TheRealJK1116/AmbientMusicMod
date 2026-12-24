package com.kieronquinn.app.ambientmusicmod.components.nowplaying

/**
 * Everything the on-device Now Playing build needs to agree on: where things live on the
 * shell side, which URLs to fetch, and which Gradle task produces the APK.
 *
 * The build runs as the `shell` user out of `/data/local/tmp` because Android 10+ refuses to
 * exec binaries from an app's own data directory, and shell cannot read app storage either -
 * every file crosses over through `IShellProxy.exec` stdin.
 */
object NowPlayingBuildConfig {

    // --------------------------------------------------------------------- repositories

    /** Source of the Now Playing fork AMM builds from and downloads releases from. */
    const val NOW_PLAYING_OWNER = "TheRealJK1116"
    const val NOW_PLAYING_REPOSITORY = "NowPlaying"

    /** Branch whose source archive is fetched for on-device builds. */
    const val SOURCE_BRANCH = "main"

    /**
     * Pinned release holding `apktool.jar`, which is gitignored but required to build and
     * carries no redistribution problem, so AMM downloads it.
     *
     * `base.apk` is deliberately **not** an asset here: it is a 127 MB Android System
     * Intelligence APK that has to come from APKMirror, which does not allow automated
     * downloads. AMM asks the user for it once and caches it - see [BASE_APK_URL].
     */
    const val BUILD_INPUTS_TAG = "build-inputs"

    /** Names AMM stages the two build inputs under. */
    const val ASSET_BASE_APK = "base.apk"
    const val ASSET_APKTOOL = "apktool.jar"

    /**
     * The pinned Android System Intelligence build the Now Playing overlay patches.
     *
     * A landing page rather than a file URL: APKMirror serves the actual download through a
     * per-session token behind bot protection, so only a human in a browser can get it. The
     * version is pinned because newer builds come from an older branch of Now Playing and do
     * not include Now Playing Summary.
     */
    const val BASE_APK_URL =
        "https://www.apkmirror.com/apk/google-inc/device-personalization-services/" +
            "device-personalization-services-u-0-droidfood-pixel6-514591756-release/" +
            "android-system-intelligence-u-0-droidfood-pixel6-514591756-2-android-apk-download/"

    /** Content type AMM requires on release APK assets - see GitHubRelease.toRelease(). */
    const val APK_CONTENT_TYPE = "application/vnd.android.package-archive"

    // ------------------------------------------------------------------------- downloads

    /** Source archive for [SOURCE_BRANCH]. GitHub wraps it in a single top-level folder. */
    fun sourceArchiveUrl(): String =
        "https://github.com/$NOW_PLAYING_OWNER/$NOW_PLAYING_REPOSITORY/archive/refs/heads/$SOURCE_BRANCH.zip"

    /**
     * Temurin JDK 17 for the device's ABI. The Adoptium API issues a stable URL that
     * redirects to whatever the current build is, so no version pinning is needed here.
     */
    fun jdkUrl(abi: String): String {
        val arch = when {
            abi.contains("aarch64") -> "aarch64"
            abi.contains("arm") -> "arm"   //32-bit ARM has no Temurin JDK 17 build
            abi.contains("x86_64") -> "x64"
            else -> "x64"
        }
        return "https://api.adoptium.net/v3/binary/latest/17/ga/linux/$arch/jdk/hotspot/normal/eclipse"
    }

    /**
     * Android command line tools. Pinned because the URL embeds a build number; bump when
     * Google rotates it. AGP downloads any further SDK packages it needs at build time once
     * licences are accepted.
     */
    const val CMDLINE_TOOLS_VERSION = "11076708"
    fun cmdlineToolsUrl(): String =
        "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_VERSION}_latest.zip"

    /** SDK packages pre-installed so the build does not have to fetch them itself. */
    val SDK_PACKAGES = listOf(
        "platform-tools",
        "platforms;android-34",
        "build-tools;34.0.0"
    )

    /** Matches [SDK_PACKAGES] - Now Playing's `overlay` module compiles against 34. */
    const val BUILD_TOOLS_VERSION = "34.0.0"

    // --------------------------------------------------------------------------- staging

    /** Root of everything the build owns on the shell side. */
    const val STAGING_ROOT = "/data/local/tmp/amm-np-build"

    const val JDK_DIR = "$STAGING_ROOT/jdk"
    const val SDK_DIR = "$STAGING_ROOT/sdk"
    const val SOURCE_DIR = "$STAGING_ROOT/source"
    const val INPUTS_DIR = "$STAGING_ROOT/inputs"
    const val GRADLE_USER_HOME = "$STAGING_ROOT/gradle-home"
    const val KEYSTORE_PATH = "$STAGING_ROOT/now-playing.p12"

    /** Where the downloaded APK sits before `pm install` reads it. */
    const val INSTALL_DIR = "/data/local/tmp/amm-np-install"
    const val STAGED_APK_PATH = "$INSTALL_DIR/now-playing.apk"

    /** Alias used for every keystore AMM generates. */
    const val KEY_ALIAS = "amm"

    // ------------------------------------------------------------------------- gradle

    /** Produces a signed `build/out-release.apk` without invoking `adb`. */
    const val GRADLE_TASK = "buildApkRelease"

    /** Relative to the project root; where [GRADLE_TASK] writes its output. */
    const val OUTPUT_APK_RELATIVE = "build/out-release.apk"

    /** Environment entries every Gradle invocation needs. */
    fun buildEnvironment(javaHome: String): Map<String, String> = mapOf(
        "JAVA_HOME" to javaHome,
        "PATH" to "$javaHome/bin:/system/bin:/system/xbin:/bin",
        "ANDROID_HOME" to SDK_DIR,
        "ANDROID_SDK_ROOT" to SDK_DIR,
        "GRADLE_USER_HOME" to GRADLE_USER_HOME,
        //Keep the daemon off: it outlives the build and would leak shell processes
        "GRADLE_OPTS" to "-Dorg.gradle.daemon=false -Xmx2048m"
    )

    /** Architectures a locally-built APK can support - see the NowPlaying brief, §3.2. */
    val SUPPORTED_BUILD_ABIS = setOf("arm64-v8a")
}

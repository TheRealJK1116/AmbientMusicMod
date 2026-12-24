package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import com.kieronquinn.app.ambientmusicmod.repositories.compareVersionTags

/**
 * How Now Playing (PAM) should be obtained for this device.
 *
 * The two "scenarios" of the install architecture map onto these values:
 *
 *  - [RELEASE]: scenario A - AMM was installed from a release, so it downloads the prebuilt
 *    Now Playing release published alongside it and installs that.
 *  - [SUPPLIED_KEY]: scenario B, part 1 - AMM was built by the user, so Now Playing is built
 *    from source and signed with the *same* keystore the user built AMM with.
 *  - [GENERATED_KEY]: scenario B, part 2 - Now Playing is built from source and signed with a
 *    key AMM generated itself. AMM records the resulting certificate and re-checks it on every
 *    launch so a swapped-out Now Playing is detected.
 */
enum class NowPlayingInstallMethod {
    RELEASE,
    SUPPLIED_KEY,
    GENERATED_KEY;

    /** True when the method produces a build made on this device rather than a downloaded APK. */
    val isLocalBuild: Boolean
        get() = this == SUPPLIED_KEY || this == GENERATED_KEY

    companion object {
        fun fromName(name: String?): NowPlayingInstallMethod? {
            return values().firstOrNull { it.name == name }
        }
    }
}

/**
 * A point-in-time view of everything the install decision needs.
 *
 * Versions are the dotted-numeric *names* (`1.3.5`) rather than version codes, because that
 * is what both GitHub tags and Now Playing's `versionName` use - the same comparison AMM
 * already applies to its own updates.
 *
 * @param installed whether the Now Playing package is present at all
 * @param installedVersion versionName of the installed package, if present
 * @param installedCertFingerprint SHA-256 fingerprint of the installed package's signer, if readable
 * @param recordedCertFingerprint fingerprint AMM recorded when it last installed Now Playing
 *   itself; null when AMM has never installed it (e.g. it was installed by something else)
 * @param latestReleaseVersion tag of the newest published release, null if the fetch failed
 *   or no release exists yet
 * @param preferLocalBuild true when the user has previously chosen a locally-built Now Playing,
 *   in which case a newer *release* must not nag them into switching back
 */
data class NowPlayingSnapshot(
    val installed: Boolean,
    val installedVersion: String? = null,
    val installedCertFingerprint: String? = null,
    val recordedCertFingerprint: String? = null,
    val latestReleaseVersion: String? = null,
    val preferLocalBuild: Boolean = false
)

/** Why Now Playing needs the user's attention, if it does. */
enum class NowPlayingRequirement {
    /** Installed, newer than any release, and matches the certificate AMM recorded. */
    NONE,

    /** Not installed at all. */
    NOT_INSTALLED,

    /**
     * Installed, but signed with a certificate other than the one AMM recorded. Either
     * something replaced Now Playing behind AMM's back, or the user reinstalled an APK
     * AMM did not build.
     */
    SIGNATURE_MISMATCH,

    /**
     * Installed and intact, but a newer release exists. Only raised when the user has not
     * pinned themselves to a local build.
     */
    UPDATE_AVAILABLE
}

/**
 * Pure decision function for the launch-time check - extracted so it can be unit tested.
 *
 * Order matters: a missing package outranks everything, and a certificate mismatch outranks a
 * version comparison because it means the installed package is not the one AMM vouched for.
 */
fun decideNowPlayingRequirement(snapshot: NowPlayingSnapshot): NowPlayingRequirement {
    if (!snapshot.installed) return NowPlayingRequirement.NOT_INSTALLED

    val recorded = snapshot.recordedCertFingerprint
    val installed = snapshot.installedCertFingerprint
    if (recorded != null && installed != null && !fingerprintsMatch(recorded, installed)) {
        return NowPlayingRequirement.SIGNATURE_MISMATCH
    }

    //The user has opted into locally-built Now Playing; a newer release is not our business.
    if (snapshot.preferLocalBuild) return NowPlayingRequirement.NONE

    val latest = snapshot.latestReleaseVersion
    val current = snapshot.installedVersion
    if (latest != null && current != null) {
        val newer = compareVersionTags(latest, current)?.let { it > 0 } ?: false
        if (newer) return NowPlayingRequirement.UPDATE_AVAILABLE
    }

    return NowPlayingRequirement.NONE
}

/** True when [decideNowPlayingRequirement] says anything at all needs doing. */
fun NowPlayingRequirement.needsAttention(): Boolean = this != NowPlayingRequirement.NONE

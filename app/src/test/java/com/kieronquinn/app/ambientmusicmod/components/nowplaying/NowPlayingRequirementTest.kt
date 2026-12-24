package com.kieronquinn.app.ambientmusicmod.components.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingRequirementTest {

    private val ammCert = "AA:BB:CC:DD"
    private val otherCert = "11:22:33:44"

    @Test
    fun `not installed demands attention`() {
        val snapshot = NowPlayingSnapshot(installed = false)
        assertEquals(NowPlayingRequirement.NOT_INSTALLED, decideNowPlayingRequirement(snapshot))
        assertTrue(decideNowPlayingRequirement(snapshot).needsAttention())
    }

    @Test
    fun `installed and current needs nothing`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            installedCertFingerprint = ammCert,
            recordedCertFingerprint = ammCert,
            latestReleaseVersion = "1.3.5"
        )
        assertEquals(NowPlayingRequirement.NONE, decideNowPlayingRequirement(snapshot))
        assertFalse(decideNowPlayingRequirement(snapshot).needsAttention())
    }

    @Test
    fun `newer release prompts an update`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            latestReleaseVersion = "1.3.6"
        )
        assertEquals(NowPlayingRequirement.UPDATE_AVAILABLE, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `older release does not prompt a downgrade`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.4.0",
            latestReleaseVersion = "1.3.6"
        )
        assertEquals(NowPlayingRequirement.NONE, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `local build preference suppresses release nagging`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            latestReleaseVersion = "9.9.9",
            preferLocalBuild = true
        )
        assertEquals(NowPlayingRequirement.NONE, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `signer mismatch outranks a version check`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            installedCertFingerprint = otherCert,
            recordedCertFingerprint = ammCert,
            latestReleaseVersion = "1.3.6"
        )
        assertEquals(NowPlayingRequirement.SIGNATURE_MISMATCH, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `no recorded fingerprint means no mismatch`() {
        //Trust-on-first-install: AMM has never installed Now Playing, so there is nothing to
        //compare against and a version check is all that applies
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            installedCertFingerprint = otherCert,
            recordedCertFingerprint = null,
            latestReleaseVersion = "1.3.5"
        )
        assertEquals(NowPlayingRequirement.NONE, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `unknown release version never prompts`() {
        val snapshot = NowPlayingSnapshot(
            installed = true,
            installedVersion = "1.3.5",
            latestReleaseVersion = null
        )
        assertEquals(NowPlayingRequirement.NONE, decideNowPlayingRequirement(snapshot))
    }

    @Test
    fun `fingerprints compare ignoring case and separators`() {
        assertTrue(fingerprintsMatch("AA:BB:CC", "aabbcc"))
        assertTrue(fingerprintsMatch("aa bb cc", "AA:BB:CC"))
        assertFalse(fingerprintsMatch("AA:BB:CC", "AA:BB:DD"))
        assertFalse(fingerprintsMatch(null, "AA:BB:CC"))
        assertFalse(fingerprintsMatch("AA:BB:CC", ""))
    }

    @Test
    fun `fingerprint formatting is uppercase colon separated`() {
        val bytes = byteArrayOf(0x0A, 0x1B.toByte(), 0xFF.toByte())
        assertEquals("0A:1B:FF", formatFingerprint(bytes))
        assertEquals(fingerprintOf(bytes), fingerprintOf(bytes))
    }
}

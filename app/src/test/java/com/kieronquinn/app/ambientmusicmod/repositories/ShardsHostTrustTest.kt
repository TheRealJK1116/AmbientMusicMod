package com.kieronquinn.app.ambientmusicmod.repositories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShardsHostTrustTest {

    //The real format: a "<versionCode>:" prefix, exactly as DEFAULT_MANIFEST_V3 uses.
    private val prefixedTrusted =
        "3099:https://storage.googleapis.com/music-iq-db/updatable_db_v3/20240901-030029/manifest.json"

    @Test
    fun `a prefixed manifest url pointing at google storage is trusted`() {
        //This is the case that regressed: Uri.parse() on "3099:https://..." yields an opaque
        //reference with no host, so the check rejected every legitimate manifest and no
        //music database download could ever start.
        assertTrue(prefixedTrusted.isTrustedShardsHost())
    }

    @Test
    fun `a plain manifest url pointing at google storage is trusted`() {
        assertTrue(
            "https://storage.googleapis.com/music-iq-db/updatable_db_v3/20240901-030029/manifest.json"
                .isTrustedShardsHost()
        )
    }

    @Test
    fun `a prefixed manifest url pointing anywhere else is rejected`() {
        assertFalse(
            "3099:https://evil.example.com/music-iq-db/updatable_db_v3/20240901-030029/manifest.json"
                .isTrustedShardsHost()
        )
    }

    @Test
    fun `a plain manifest url pointing anywhere else is rejected`() {
        assertFalse(
            "https://evil.example.com/music-iq-db/updatable_db_v3/20240901-030029/manifest.json"
                .isTrustedShardsHost()
        )
    }

    @Test
    fun `a lookalike host is rejected`() {
        assertFalse("3099:https://storage.googleapis.com.evil.com/x".isTrustedShardsHost())
        assertFalse("3099:https://storage.googleapis.com@evil.com/x".isTrustedShardsHost())
        assertFalse("3099:https://evil.com/storage.googleapis.com/x".isTrustedShardsHost())
    }

    @Test
    fun `a host carrying a port is still matched`() {
        assertTrue("3099:https://storage.googleapis.com:443/x".isTrustedShardsHost())
    }

    @Test
    fun `garbage and empty input are rejected rather than trusted`() {
        assertFalse("".isTrustedShardsHost())
        assertFalse("not a url at all".isTrustedShardsHost())
        assertFalse("3099:".isTrustedShardsHost())
        assertFalse("://".isTrustedShardsHost())
    }

    @Test
    fun `describeShardsHost reports the host actually found`() {
        //Shown in the failure message when the trust check rejects a manifest, so it has to
        //name the real host rather than an empty string.
        assertEquals("storage.googleapis.com", prefixedTrusted.describeShardsHost())
        assertEquals(
            "storage.googleapis.com",
            "https://storage.googleapis.com/x".describeShardsHost()
        )
        assertEquals("evil.example.com", "3099:https://evil.example.com/x".describeShardsHost())
        //Userinfo must not be mistaken for the host
        assertEquals("evil.com", "3099:https://storage.googleapis.com@evil.com/x".describeShardsHost())
        //Port is not part of the host
        assertEquals(
            "storage.googleapis.com",
            "3099:https://storage.googleapis.com:443/x".describeShardsHost()
        )
    }

    @Test
    fun `check steps are reported in execution order`() {
        //The UI renders these as "step N of 4", so the ordinals must match the order the
        //repository actually runs them.
        val steps = ShardsRepository.ShardCheckStep.values()
        assertEquals(4, steps.size)
        assertEquals(ShardsRepository.ShardCheckStep.FETCH_MANIFEST, steps[0])
        assertEquals(ShardsRepository.ShardCheckStep.VERIFY_HOST, steps[1])
        assertEquals(ShardsRepository.ShardCheckStep.PARSE_MANIFEST_URL, steps[2])
        assertEquals(ShardsRepository.ShardCheckStep.READ_LOCAL_INDEX, steps[3])
        //Every step must be able to name itself in the UI
        steps.forEach { assertTrue(it.label != 0) }
    }
}

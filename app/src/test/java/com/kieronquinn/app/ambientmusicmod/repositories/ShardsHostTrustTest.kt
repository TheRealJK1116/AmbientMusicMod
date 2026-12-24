package com.kieronquinn.app.ambientmusicmod.repositories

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
}

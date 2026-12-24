package com.kieronquinn.app.ambientmusicmod.repositories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTagTest {

    @Test
    fun `plain dotted numeric tags are releases`() {
        assertTrue(isReleaseVersionTag("1.3.5"))
        assertTrue(isReleaseVersionTag("2.4.1"))
        assertTrue(isReleaseVersionTag("1.0"))
    }

    @Test
    fun `a leading v is accepted`() {
        assertTrue(isReleaseVersionTag("v2.4.1"))
        assertEquals(compareVersionTags("v1.3.6", "1.3.5")!! > 0, true)
    }

    @Test
    fun `pinned maintenance tags are not releases`() {
        //This is the guard that stops `build-inputs` being mistaken for the latest Now Playing
        assertFalse(isReleaseVersionTag("build-inputs"))
        assertFalse(isReleaseVersionTag("latest"))
        assertFalse(isReleaseVersionTag("nightly"))
    }

    @Test
    fun `blank and malformed tags are rejected`() {
        assertFalse(isReleaseVersionTag(null))
        assertFalse(isReleaseVersionTag(""))
        assertFalse(isReleaseVersionTag("   "))
        assertFalse(isReleaseVersionTag("1.3.5-beta"))
        assertFalse(isReleaseVersionTag("v"))
        assertFalse(isReleaseVersionTag("release-1.3.5"))
    }

    @Test
    fun `amm hotfix tags are treated as releases`() {
        //v2.5.0_01 is AMM's own hotfix convention. Filtering it out meant getCurrentRelease()
        //could never return it, so the in-app updater never offered the hotfix to anyone.
        assertTrue(isReleaseVersionTag("v2.5.0_01"))
        assertTrue(isReleaseVersionTag("2.5.0_01"))
        assertTrue(isReleaseVersionTag("2.5.0_1"))
        //...while non-version tags stay filtered
        assertFalse(isReleaseVersionTag("2.5.0_beta"))
        assertFalse(isReleaseVersionTag("build-inputs"))
    }

    @Test
    fun `hotfix tags order after the release they fix`() {
        assertTrue(compareVersionTags("2.5.0_02", "2.5.0_01")!! > 0)
        assertTrue(compareVersionTags("2.5.0_01", "2.5.0_02")!! < 0)
        assertEquals(0, compareVersionTags("2.5.0_01", "2.5.0_01"))
    }

    @Test
    fun `a hotfix release is offered as an update to the base release`() {
        val release = githubRelease("2.5.0_01")
        val state = decideUpdateState("2.5.0", 250L, release)
        assertTrue(state is UpdatesRepository.UpdateState.UpdateAvailable)
    }

    @Test
    fun `version comparison orders correctly`() {
        assertTrue(compareVersionTags("1.3.6", "1.3.5")!! > 0)
        assertTrue(compareVersionTags("1.3.5", "1.3.6")!! < 0)
        assertEquals(0, compareVersionTags("1.3.5", "1.3.5"))
        //Different segment counts fall back to null rather than guessing
        assertNull(compareVersionTags("1.3", "1.3.5"))
    }

    @Test
    fun `update state treats a newer tag as an update`() {
        val release = githubRelease("1.3.6")
        val state = decideUpdateState("1.3.5", 135L, release)
        assertTrue(state is UpdatesRepository.UpdateState.UpdateAvailable)
    }

    @Test
    fun `update state treats an older tag as up to date`() {
        val release = githubRelease("1.3.4")
        val state = decideUpdateState("1.3.5", 135L, release)
        assertTrue(state is UpdatesRepository.UpdateState.UpToDate)
    }

    private fun githubRelease(tag: String): com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease {
        //GitHubRelease's fields are populated by Gson; build one through the parser the app
        //actually uses so this test does not depend on reflection
        val json = """{"tag_name":"$tag","name":"$tag","prerelease":false,"body":"b",
            "assets":[{"name":"a.apk","browser_download_url":"https://example.com/a.apk",
            "content_type":"application/vnd.android.package-archive"}]}"""
        return com.google.gson.Gson().fromJson(
            json,
            com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease::class.java
        )
    }
}

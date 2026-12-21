package com.kieronquinn.app.ambientmusicmod.repositories

import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateStateDeciderTest {

    private val gson = Gson()

    private fun release(tag: String): GitHubRelease {
        return gson.fromJson("""{"tag_name":"$tag"}""", GitHubRelease::class.java)
    }

    @Test
    fun localVersionMatchingRemoteIsUpToDate() {
        val state = decideUpdateState("1.2.3", 123L, release("1.2.3"))
        assertEquals(UpdateState.UpToDate("1.2.3", 123L), state)
    }

    @Test
    fun olderAndEquivalentTagsNeverPromptForAnUpdate() {
        for (tag in listOf("2.4", "v2.4.0", "2.3.99", "v2.4.1", "2.4.1.0")) {
            assertEquals(tag, UpdateState.UpToDate("2.4.1", 241L),
                decideUpdateState("2.4.1", 241L, release(tag)))
        }
    }

    @Test
    fun comparesComponentsNumericallyAndPreservesOriginalTag() {
        val remote = release("v2.10")
        assertEquals(UpdateState.UpdateAvailable("2.9.9", 299L, "v2.10", remote),
            decideUpdateState("2.9.9", 299L, remote))
    }

    @Test
    fun unrecognizedTagsDoNotTriggerUpdates() {
        for (tag in listOf("latest", "v2.5-beta", "2..5", "")) {
            assertEquals(tag, UpdateState.FailedToFetchUpdate,
                decideUpdateState("2.4.1", 241L, release(tag)))
        }
    }

    @Test
    fun newerRemoteTagReportsUpdateAvailable() {
        val remote = release("1.2.4")
        val state = decideUpdateState("1.2.3", 123L, remote)
        assertEquals(
            UpdateState.UpdateAvailable("1.2.3", 123L, "1.2.4", remote),
            state
        )
    }

    @Test
    fun missingLocalInstallReportsNotInstalled() {
        val remote = release("2.0.0")
        val state = decideUpdateState(null, null, remote)
        assertEquals(UpdateState.NotInstalled("2.0.0", remote), state)
    }

    @Test
    fun missingRemoteReleaseWithLocalInstallReportsFailedToFetch() {
        val state = decideUpdateState("1.2.3", 123L, null)
        assertEquals(UpdateState.FailedToFetchUpdate, state)
    }

    @Test
    fun releaseWithTagButNoLocalVersionReportsNotInstalled() {
        val remote = release("2.0.0")
        val state = decideUpdateState(null, 42L, remote)
        assertEquals(UpdateState.NotInstalled("2.0.0", remote), state)
    }

    @Test
    fun nothingAvailableReportsFailedInitialFetch() {
        val state = decideUpdateState(null, null, null)
        assertEquals(UpdateState.FailedToFetchInitial, state)
    }

    @Test
    fun remoteReleaseWithoutTagIsTreatedAsFailedFetch() {
        val remote = gson.fromJson("""{"name":"no tag"}""", GitHubRelease::class.java)
        val state = decideUpdateState("1.2.3", 123L, remote)
        assertEquals(UpdateState.FailedToFetchUpdate, state)
    }
}

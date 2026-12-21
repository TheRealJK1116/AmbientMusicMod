package com.kieronquinn.app.ambientmusicmod.repositories

import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for the update state machine ([decideUpdateState]).
 *
 * Note: the current contract treats *any* tag difference as an update, including a
 * lower remote tag (known issue I5 in CODEBASE_AUDIT.md — documented, not fixed here).
 */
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
    fun differentRemoteTagReportsUpdateAvailable() {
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

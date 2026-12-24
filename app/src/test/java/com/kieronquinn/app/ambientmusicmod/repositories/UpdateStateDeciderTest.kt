package com.kieronquinn.app.ambientmusicmod.repositories

import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for the update state machine ([decideUpdateState]).
 *
 * I5 fix: a remote version is only an update when it is *newer* than the local version
 * (semantic comparison); a lower/equal remote tag is treated as up-to-date, and prereleases
 * are filtered out before reaching this function.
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
    fun higherRemoteTagWithExtraSegmentReportsUpdateAvailable() {
        val remote = release("1.2.3.1")
        val state = decideUpdateState("1.2.3", 123L, remote)
        assertEquals(
            UpdateState.UpdateAvailable("1.2.3", 123L, "1.2.3.1", remote),
            state
        )
    }

    @Test
    fun lowerRemoteTagIsNotAnUpdate() {
        //I5: a downgraded/older remote tag must not be offered as an update.
        val remote = release("1.2.2")
        val state = decideUpdateState("1.2.3", 123L, remote)
        assertEquals(UpdateState.UpToDate("1.2.3", 123L), state)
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

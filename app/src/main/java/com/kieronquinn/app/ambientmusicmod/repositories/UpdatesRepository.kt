package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Context
import android.content.pm.PackageManager.NameNotFoundException
import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.BuildConfig
import com.kieronquinn.app.ambientmusicmod.PACKAGE_NAME_PAM
import com.kieronquinn.app.ambientmusicmod.model.github.GitHubRelease
import com.kieronquinn.app.ambientmusicmod.model.update.CachedGitHubRelease
import com.kieronquinn.app.ambientmusicmod.providers.GitHubProvider
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository.UpdateState
import com.kieronquinn.app.ambientmusicmod.utils.extensions.getPackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.Instant

interface UpdatesRepository {

    val containerCheckUpdatesBus: Flow<Long>

    fun getUpdatesFolder(context: Context): File
    fun clearUpdatesFolder(folder: File)
    suspend fun containerCheckForUpdates()
    suspend fun isAnyUpdateAvailable(): Boolean
    fun doesPAMSupportSummaryAndEditing(): Boolean

    suspend fun getPAMUpdateState(
        ignoreLocal: Boolean = false,
        ignoreCache: Boolean = false
    ): UpdateState

    suspend fun getAMMUpdateState(
        ignoreCache: Boolean = false
    ): UpdateState

    /**
     * Fetches a single release by tag, bypassing the "latest release" logic entirely.
     *
     * Used for pinned, non-version releases such as `build-inputs` - the assets the on-device
     * build needs before it can compile anything. Never use this for update checks.
     */
    suspend fun getReleaseByTag(tag: String): GitHubRelease?

    /**
     * The newest stable, version-tagged release, regardless of what is currently installed.
     * This is what the "download the prebuilt Now Playing" path installs.
     */
    suspend fun getLatestRelease(): GitHubRelease?

    sealed class UpdateState {
        data class NotInstalled(
            val remoteVersion: String,
            val release: GitHubRelease
        ): UpdateState()
        object FailedToFetchUpdate: UpdateState()
        object FailedToFetchInitial: UpdateState()
        data class UpToDate(
            val localVersion: String,
            val localVersionCode: Long
        ): UpdateState()
        data class UpdateAvailable(
            val localVersion: String,
            val localVersionCode: Long,
            val remoteVersion: String,
            val release: GitHubRelease
        ): UpdateState()
    }

}

/**
 * Pure decision logic for the update state machine, extracted for unit testing.
 *
 * Fixes I5: a remote version is only treated as an "update" when it is actually *newer*
 * than the local version (semantic tag comparison). Previously any tag difference counted
 * as an update, so a lower remote tag (e.g. after a downgrade or mis-sorted release) was
 * wrongly offered. Prereleases are filtered out before reaching this function (see
 * [GitHubProvider.getCurrentRelease]).
 */
internal fun decideUpdateState(
    localVersion: String?,
    localVersionCode: Long?,
    remoteRelease: GitHubRelease?
): UpdateState {
    val remoteVersion = remoteRelease?.tag
    return when {
        localVersion != null && localVersionCode != null && remoteRelease != null &&
                remoteVersion != null -> {
            if (remoteVersion == localVersion) {
                UpdateState.UpToDate(localVersion, localVersionCode)
            } else {
                val isNewer = compareVersionTags(remoteVersion, localVersion)
                    ?.let { it > 0 } ?: (remoteVersion != localVersion)
                if (isNewer) {
                    UpdateState.UpdateAvailable(
                        localVersion,
                        localVersionCode,
                        remoteVersion,
                        remoteRelease
                    )
                } else {
                    //Remote is older/equal (or unparseable and equal string) — not an update.
                    UpdateState.UpToDate(localVersion, localVersionCode)
                }
            }
        }
        localVersion == null && remoteRelease !=  null && remoteVersion != null -> {
            UpdateState.NotInstalled(remoteVersion, remoteRelease)
        }
        localVersion != null && localVersionCode != null && remoteVersion != null -> {
            UpdateState.UpToDate(localVersion, localVersionCode)
        }
        remoteVersion == null && localVersion != null -> {
            UpdateState.FailedToFetchUpdate
        }
        else -> UpdateState.FailedToFetchInitial
    }
}

/**
 * True when [tag] looks like a dotted-numeric release version (`1.3.5`, `v2.4.1`).
 *
 * Pinned maintenance releases such as `build-inputs` must never be selected as "the current
 * release", so anything that is not a version tag is filtered out of update checks. Kept
 * separate and pure so it can be unit tested.
 */
internal fun isReleaseVersionTag(tag: String?): Boolean {
    if (tag.isNullOrBlank()) return false
    //AMM hotfix releases are tagged "<version>_<nn>" (e.g. v2.5.0_01). Treating the
    //underscore as a separator lets that suffix validate as a numeric component; without it
    //the app's own hotfix tags were filtered out of every update check, so the updater could
    //never offer them.
    val normalised = tag.trim().removePrefix("v").replace('_', '.')
    if (normalised.isEmpty()) return false
    val parts = normalised.split('.')
    if (parts.isEmpty()) return false
    return parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } }
}

/**
 * Compares two dotted-numeric version tags (e.g. "1.2.3", "v2.4"), returning a negative,
 * zero or positive value. Returns null when either tag isn't a parseable dotted-numeric
 * version (so callers can fall back to a simpler comparison).
 */
internal fun compareVersionTags(a: String, b: String): Int? {
    //The "_nn" hotfix separator is treated like "." so 2.5.0_01 and 2.5.0_02 compare as
    //4-component versions. Length mismatches still return null, preserving the documented
    //fall-back for callers.
    val pa = a.trim().removePrefix("v").replace('_', '.').split('.').mapNotNull { it.toIntOrNull() }
    val pb = b.trim().removePrefix("v").replace('_', '.').split('.').mapNotNull { it.toIntOrNull() }
    if (pa.isEmpty() || pb.isEmpty() || pa.size != pb.size) return null
    for (i in pa.indices) {
        val c = pa[i].compareTo(pb[i])
        if (c != 0) return c
    }
    return 0
}

class UpdatesRepositoryImpl(
    private val gson: Gson,
    context: Context
): UpdatesRepository {

    companion object {
        private val CACHE_TIMEOUT = Duration.ofHours(12).toMillis()
        private const val MIN_SUMMARY_AND_EDIT_CODE = 120L
    }

    private val packageManager = context.packageManager
    private val updatesCacheDir = File(context.cacheDir, "updates")
    private val pamProvider = GitHubProvider.getGitHubProvider("NowPlaying")
    private val ammProvider = GitHubProvider.getGitHubProvider("AmbientMusicMod")

    override val containerCheckUpdatesBus = MutableStateFlow(System.currentTimeMillis())

    override fun getUpdatesFolder(context: Context): File {
        return File(context.externalCacheDir, "updates").apply {
            mkdirs()
        }
    }

    override fun clearUpdatesFolder(folder: File) {
        if(!folder.exists()) return //Already deleted
        folder.listFiles()?.forEach { it.delete() }
    }

    override suspend fun containerCheckForUpdates() {
        containerCheckUpdatesBus.emit(System.currentTimeMillis())
    }

    override suspend fun getPAMUpdateState(
        ignoreLocal: Boolean,
        ignoreCache: Boolean
    ): UpdateState = withContext(
        Dispatchers.IO
    ) {
        val localAsiInfo = try {
            packageManager.getPackageInfoCompat(PACKAGE_NAME_PAM)
        }catch (e: Exception){
            null
        }
        getRelease(
            localAsiInfo?.versionName,
            localAsiInfo?.longVersionCode,
            pamProvider,
            "pam",
            ignoreCache
        )
    }

    override suspend fun getAMMUpdateState(ignoreCache: Boolean): UpdateState = withContext(
        Dispatchers.IO
    ) {
        getRelease(
            BuildConfig.TAG_NAME,
            BuildConfig.VERSION_CODE.toLong(),
            ammProvider,
            "amm",
            ignoreCache
        )
    }

    override suspend fun isAnyUpdateAvailable(): Boolean {
        val pam = getPAMUpdateState()
        val amm = getAMMUpdateState()
        return when {
            pam is UpdateState.UpdateAvailable -> true
            amm is UpdateState.UpdateAvailable -> true
            pam is UpdateState.NotInstalled -> true
            amm is UpdateState.NotInstalled -> true
            else -> false
        }
    }

    override fun doesPAMSupportSummaryAndEditing(): Boolean {
        return try {
            packageManager.getPackageInfoCompat(PACKAGE_NAME_PAM)
                .longVersionCode >= MIN_SUMMARY_AND_EDIT_CODE
        }catch (e: NameNotFoundException){
            false
        }
    }

    private fun getRelease(
        localVersion: String?,
        localVersionCode: Long?,
        provider: GitHubProvider,
        repository: String,
        ignoreCache: Boolean = false
    ): UpdateState {
        val cachedRelease = if(ignoreCache) null else getUpdateCache(repository)
        val remoteRelease = cachedRelease ?: provider.getCurrentRelease()?.also {
            it.cacheRelease(repository)
        }
        return decideUpdateState(localVersion, localVersionCode, remoteRelease)
    }

    private fun GitHubProvider.getCurrentRelease(): GitHubRelease? {
        val releases = try {
            getReleases().execute().body()
        }catch (e: Exception){
            null
        } ?: return null
        //I5: never treat a prerelease as a stable update.
        //Also skip non-version tags such as the pinned `build-inputs` release: it is listed
        //alongside real releases and would otherwise be mistaken for "the latest Now Playing",
        //which would make AMM try to install base.apk as the app.
        return releases.firstOrNull {
            it.prerelease != true && isReleaseVersionTag(it.tag)
        }
    }

    override suspend fun getReleaseByTag(tag: String): GitHubRelease? = withContext(Dispatchers.IO) {
        try {
            pamProvider.getRelease(tag).execute().body()
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun getLatestRelease(): GitHubRelease? = withContext(Dispatchers.IO) {
        //Runs through the same cache as the normal update check so the launch-time Now Playing
        //check does not hit the GitHub API on every single app start
        val state = getRelease(null, null, pamProvider, "pam")
        (state as? UpdateState.NotInstalled)?.release
    }

    private fun getUpdateCache(repository: String): GitHubRelease? {
        updatesCacheDir.mkdirs()
        val file = File(updatesCacheDir, "${repository}_${BuildConfig.VERSION_CODE}")
        if(!file.exists()) return null
        val cachedRelease = try {
            gson.fromJson(file.readText(), CachedGitHubRelease::class.java)
        }catch (e: Exception){
            null
        } ?: return null
        val cacheAge = Duration.between(
            Instant.ofEpochMilli(cachedRelease.timestamp), Instant.now()
        ).toMillis()
        if(cacheAge > CACHE_TIMEOUT) return null
        return cachedRelease.release
    }

    private fun GitHubRelease.cacheRelease(repository: String) {
        updatesCacheDir.mkdirs()
        val file = File(updatesCacheDir, "${repository}_${BuildConfig.VERSION_CODE}")
        val cachedRelease = gson.toJson(CachedGitHubRelease(System.currentTimeMillis(), this))
        file.writeText(cachedRelease)
    }

}
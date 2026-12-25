package com.kieronquinn.app.ambientmusicmod.ui.screens.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.TrafficStats
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kieronquinn.app.ambientmusicmod.PACKAGE_NAME_PAM
import com.kieronquinn.app.ambientmusicmod.components.navigation.ContainerNavigation
import com.kieronquinn.app.ambientmusicmod.components.navigation.RootNavigation
import com.kieronquinn.app.ambientmusicmod.model.settings.BaseSettingsItem
import com.kieronquinn.app.ambientmusicmod.model.settings.BaseSettingsItemType
import com.kieronquinn.app.ambientmusicmod.model.update.Release
import com.kieronquinn.app.ambientmusicmod.model.update.toRelease
import com.kieronquinn.app.ambientmusicmod.repositories.DeviceConfigRepository
import com.kieronquinn.app.ambientmusicmod.repositories.SettingsRepository
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardDownloadState
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardUpdateRequest
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardsState
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository.UpdateState
import com.kieronquinn.app.ambientmusicmod.ui.screens.container.ContainerFragmentDirections
import com.kieronquinn.app.ambientmusicmod.utils.extensions.firstNotNull
import com.kieronquinn.app.ambientmusicmod.utils.extensions.getNetworkCapabilities
import com.kieronquinn.app.ambientmusicmod.utils.extensions.isCharging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

abstract class UpdatesViewModel: ViewModel() {

    abstract fun reload(clearCache: Boolean = false)
    abstract val state: StateFlow<State>

    abstract fun onShardsUpdateClicked(shardsState: ShardsState)
    abstract fun onShardsViewTracksClicked()
    abstract fun onCountryClicked()
    abstract fun onAdditionalCountries()
    abstract fun onAMMUpdateClicked(label: String, updateState: UpdateState)
    abstract fun onPAMUpdateClicked(label: String, updateState: UpdateState)

    abstract fun onContributorsClicked()
    abstract fun onDonateClicked()
    abstract fun onGitHubClicked()
    abstract fun onLibrariesClicked()
    abstract fun onTwitterClicked()
    abstract fun onXdaClicked()

    abstract fun onAutomaticDatabaseUpdatesChanged(enabled: Boolean)

    sealed class State {
        object Loading: State()
        data class Loaded(
            val shardsState: ShardsState,
            val ammState: UpdateState,
            val pamState: UpdateState,
            val automaticDatabaseUpdates: Boolean,
            val supportsMultipleCountries: Boolean
        ): State() {
            override fun equals(other: Any?): Boolean {
                return false
            }
        }
    }

    sealed class UpdatesSettingsItem(val type: ItemType): BaseSettingsItem(type) {

        data class Shards(
            val shardsState: ShardsState,
            val multipleCountriesSupported: Boolean,
            val onUpdateClicked: (ShardsState) -> Unit,
            val onViewTracksClicked: () -> Unit,
            val onCountryClicked: () -> Unit,
            val onAdditionalCountriesClicked: () -> Unit,
        ): UpdatesSettingsItem(ItemType.SHARDS)

        data class AMM(
            val updateState: UpdateState,
            val onUpdateClicked: (UpdateState) -> Unit
        ): UpdatesSettingsItem(ItemType.AMM)

        data class PAM(
            val updateState: UpdateState,
            val onUpdateClicked: (UpdateState) -> Unit
        ): UpdatesSettingsItem(ItemType.PAM)

        data class About(
            val onContributorsClicked: () -> Unit,
            val onDonateClicked: () -> Unit,
            val onGitHubClicked: () -> Unit,
            val onTwitterClicked: () -> Unit,
            val onXdaClicked: () -> Unit,
            val onLibrariesClicked: () -> Unit
        ): UpdatesSettingsItem(ItemType.ABOUT)

        enum class ItemType: BaseSettingsItemType {
            SHARDS, AMM, PAM, ABOUT
        }
    }

}

class UpdatesViewModelImpl(
    private val shardsRepository: ShardsRepository,
    private val updatesRepository: UpdatesRepository,
    private val rootNavigation: RootNavigation,
    private val navigation: ContainerNavigation,
    private val deviceConfigRepository: DeviceConfigRepository,
    settingsRepository: SettingsRepository,
    //A property rather than a plain parameter: pamRxBytes() reads the package manager from
    //a member function, and constructor parameters are not visible outside initialisers.
    private val context: Context
): UpdatesViewModel() {

    companion object {
        private const val TAG = "UpdatesViewModel"
        private const val LINK_TWITTER = "https://kieronquinn.co.uk/redirect/AmbientMusicMod/twitter"
        private const val LINK_GITHUB = "https://kieronquinn.co.uk/redirect/AmbientMusicMod/github"
        private const val LINK_XDA = "https://kieronquinn.co.uk/redirect/AmbientMusicMod/xda"
        private const val LINK_DONATE = "https://kieronquinn.co.uk/redirect/AmbientMusicMod/donate"
        private const val MIN_MULTIPLE_COUNTRIES_VERSION_CODE = 120L
    }

    private val reloadBus = MutableStateFlow(Pair(System.currentTimeMillis(), false))
    private val automaticDatabaseUpdates = settingsRepository.automaticMusicDatabaseUpdates

    private fun getAmmState(clearCache: Boolean) = flow {
        emit(updatesRepository.getAMMUpdateState(clearCache))
    }.flowOn(Dispatchers.IO)

    private fun getPamState(clearCache: Boolean) = flow {
        emit(updatesRepository.getPAMUpdateState(ignoreCache = clearCache))
    }.flowOn(Dispatchers.IO)

    /**
     * Live view of what Now Playing is doing: how many files it reports as active, and
     * whether it is blocked on Wi-Fi or charging.
     */
    /**
     * Live view of what Now Playing is doing: how many files it reports as active, how many
     * bytes have actually arrived, and whether data is still moving.
     *
     * The provider only reports the *number* of active downloads, so bytes come from
     * Now Playing's own network counters instead. Those are what turn "1 files active"
     * - which looks identical whether the download is flying or frozen - into a real
     * percentage, a transfer rate, and an explicit stall.
     */
    private data class DownloadProgress(
        val state: ShardDownloadState?,
        val count: Int,
        val downloadedBytes: Long,
        val bytesPerSecond: Long,
        val elapsedMillis: Long,
        val stalled: Boolean
    )

    private var downloadStartedAt: Long? = null
    private var baselineRxBytes: Long = -1
    private var lastRxBytes: Long = -1
    private var lastRxChangeAt: Long = 0

    /**
     * Bytes Now Playing has received, or -1 when the platform will not report per-app
     * counters. Never treated as zero: an unsupported device must fall back to an
     * indeterminate bar rather than a progress line stuck at 0%.
     */
    private fun pamRxBytes(): Long = try {
        val uid = context.packageManager.getApplicationInfo(PACKAGE_NAME_PAM, 0).uid
        TrafficStats.getUidRxBytes(uid)
    }catch (e: Exception){
        -1L
    }

    private val downloadProgress = combine(
        shardsRepository.getCurrentDownloads(),
        deviceConfigRepository.superpacksRequireWiFi.asFlow(),
        deviceConfigRepository.superpacksRequireCharging.asFlow(),
        context.getNetworkCapabilities(),
        context.isCharging()
    ) { downloadCount, requireWifi, requireCharging, capabilities, charging ->
        if(downloadCount == 0){
            //Clear the baseline so the next download starts measuring from a clean point.
            downloadStartedAt = null
            baselineRxBytes = -1
            lastRxBytes = -1
            lastRxChangeAt = 0
            return@combine DownloadProgress(null, 0, -1, -1, -1, false)
        }
        val state = when {
            !capabilities.unmetered && capabilities.hasInternet && requireWifi -> {
                ShardDownloadState.WAITING_FOR_NETWORK
            }
            !capabilities.hasInternet -> {
                ShardDownloadState.WAITING_FOR_NETWORK
            }
            !charging && requireCharging -> {
                ShardDownloadState.WAITING_FOR_CHARGING
            }
            else -> ShardDownloadState.DOWNLOADING
        }
        val now = System.currentTimeMillis()
        val rx = pamRxBytes()
        if(downloadStartedAt == null){
            downloadStartedAt = now
            baselineRxBytes = rx
            lastRxBytes = rx
            lastRxChangeAt = now
        }
        val elapsed = now - (downloadStartedAt ?: now)
        val downloaded = if(baselineRxBytes >= 0 && rx >= 0){
            (rx - baselineRxBytes).coerceAtLeast(0L)
        }else -1L
        val rate = if(downloaded >= 0 && elapsed > 0){
            downloaded * 1000L / elapsed
        }else -1L
        //No new bytes for 15s while a download is still reported as active is a stall.
        val stalled = rx >= 0 && rx == lastRxBytes && (now - lastRxChangeAt) > 15_000L
        if(rx >= 0 && rx != lastRxBytes){
            lastRxBytes = rx
            lastRxChangeAt = now
        }
        DownloadProgress(state, downloadCount, downloaded, rate, elapsed, stalled)
    }

    private val updateRequestBus = MutableStateFlow<ShardUpdateRequest?>(null)
    private var downloadSeenSinceRequest = false
    private var lastAutoRequestedUrl: String? = null

    override val state = reloadBus.flatMapLatest {
        combine(
            getAmmState(it.second),
            getPamState(it.second),
            downloadProgress,
            automaticDatabaseUpdates.asFlow(),
            updateRequestBus
        ) { amm, pam, download, automaticUpdates, request ->
            //Flips to true the moment Now Playing reports an active file, and stays true
            //until the next request. That is what lets "never started" be told apart from
            // "started and finished".
            if(download.count > 0) downloadSeenSinceRequest = true
            val shards = shardsRepository.getShardsState(it.second).firstNotNull().apply {
                downloadState = download.state
                downloadCount = download.count
                downloadedBytes = download.downloadedBytes
                downloadRate = download.bytesPerSecond
                downloadElapsed = download.elapsedMillis
                downloadStalled = download.stalled
                updateRequest = request?.copy(downloadStarted = downloadSeenSinceRequest)
            }
            val supportsMultipleCountries = when(pam) {
                is UpdateState.UpToDate -> {
                    pam.localVersionCode >= MIN_MULTIPLE_COUNTRIES_VERSION_CODE
                }
                is UpdateState.UpdateAvailable -> {
                    pam.localVersionCode >= MIN_MULTIPLE_COUNTRIES_VERSION_CODE
                }
                else -> false
            }
            val remote = shards.remote
            if(automaticUpdates && shards.updateAvailable && remote != null){
                //Automatically apply the update, this will trigger a download if possible.
                //Launched rather than awaited: the state flow must not block on Now Playing's
                //availability, which can take up to the bind timeout on a cold miss.
                viewModelScope.launch { requestShardUpdate(remote.url, automatic = true) }
            }
            State.Loaded(shards, amm, pam, automaticUpdates, supportsMultipleCountries)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, State.Loading)

    /**
     * Writes the index URL that tells Now Playing to download, and records what actually
     * happened. The card needs the record because writing the URL immediately makes
     * local == remote, so without it the screen flips to "Up to date" and looks like nothing
     * was attempted.
     *
     * The hand-off is recorded only once it is known - "Handed to Now Playing" used to be
     * claimed unconditionally, which hid the case where the service was unreachable and no
     * download was ever started.
     */
    private suspend fun requestShardUpdate(url: String, automatic: Boolean) {
        //The automatic path re-runs on every emission of the state flow, so it must only
        //act once per URL or it would loop on its own state change.
        if(automatic && lastAutoRequestedUrl == url) return
        lastAutoRequestedUrl = url
        downloadSeenSinceRequest = false
        Log.i(
            TAG,
            "${if(automatic) "Auto-handing" else "Handing"} music database update to Now Playing: $url"
        )
        val delivered = deviceConfigRepository.handOffIndexManifest(url)
        updateRequestBus.value = ShardUpdateRequest(System.currentTimeMillis(), false, delivered)
        if(!delivered){
            Log.w(TAG, "Music database update could not be handed to Now Playing")
        }
    }

    override fun reload(clearCache: Boolean) {
        viewModelScope.launch {
            reloadBus.emit(Pair(System.currentTimeMillis(), clearCache))
        }
    }

    override fun onShardsUpdateClicked(shardsState: ShardsState) {
        viewModelScope.launch {
            val remoteUrl = shardsState.remote?.url ?: run {
                //Previously this returned silently, so tapping Update with an unavailable
                //manifest did nothing at all with no way to tell why.
                Log.w(TAG, "Update tapped but no remote manifest: ${shardsState.checkResult}")
                return@launch
            }
            requestShardUpdate(remoteUrl, automatic = false)
        }
    }

    override fun onCountryClicked() {
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToCountryPickerFragment())
        }
    }

    override fun onAdditionalCountries() {
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToSettingsExtraCountryPickerFragment())
        }
    }

    override fun onAMMUpdateClicked(label: String, updateState: UpdateState) {
        val release = updateState.toRelease(label) ?: return
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToUpdatesDownloadFragment(release))
        }
    }

    override fun onPAMUpdateClicked(label: String, updateState: UpdateState) {
        val release = updateState.toRelease(label) ?: return
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToUpdatesDownloadFragment(release))
        }
    }

    private fun UpdateState.toRelease(label: String): Release? {
        return when(this){
            is UpdateState.UpdateAvailable -> Pair(localVersion, release)
            is UpdateState.NotInstalled -> Pair("", release)
            else -> null
        }?.let {
            it.second.toRelease(label, it.first)
        }
    }

    override fun onShardsViewTracksClicked() {
        viewModelScope.launch {
            rootNavigation.navigate(ContainerFragmentDirections.actionContainerFragmentToTracklistFragment())
        }
    }

    override fun onAutomaticDatabaseUpdatesChanged(enabled: Boolean) {
        viewModelScope.launch {
            automaticDatabaseUpdates.set(enabled)
        }
    }

    override fun onContributorsClicked() {
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToContributorsFragment())
        }
    }

    override fun onDonateClicked() {
        viewModelScope.launch {
            navigation.navigate(LINK_DONATE.toIntent())
        }
    }

    override fun onGitHubClicked() {
        viewModelScope.launch {
            navigation.navigate(LINK_GITHUB.toIntent())
        }
    }

    override fun onLibrariesClicked() {
        viewModelScope.launch {
            navigation.navigate(UpdatesFragmentDirections.actionUpdatesFragmentToOssLicensesMenuActivity())
        }
    }

    override fun onTwitterClicked() {
        viewModelScope.launch {
            navigation.navigate(LINK_TWITTER.toIntent())
        }
    }

    override fun onXdaClicked() {
        viewModelScope.launch {
            navigation.navigate(LINK_XDA.toIntent())
        }
    }

    private fun String.toIntent(): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse(this@toIntent)
        }
    }

}
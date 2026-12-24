package com.kieronquinn.app.ambientmusicmod.ui.screens.nowplayingbuild

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingBuildConfig
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingInstallMethod
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.repositories.NowPlayingBuildRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

abstract class NowPlayingBuildViewModel: ViewModel() {

    abstract val state: StateFlow<State>
    abstract val logText: StateFlow<String>

    abstract fun onDownloadRelease()
    abstract fun onBuildGenerated()
    abstract fun onBuildSupplied(key: NowPlayingBuildRepository.SuppliedKey)
    abstract fun onCancel()
    abstract fun onRetry()
    abstract fun onDismissFailure()
    abstract fun onUninstallAndRetry()

    sealed class State {
        /** Working out what is installed and what needs doing. */
        object Loading: State()

        /** Nothing running - offer the methods that apply right now. */
        data class Ready(
            val requirement: NowPlayingRequirement,
            val abiSupported: Boolean
        ): State()

        data class Running(
            val step: NowPlayingBuildRepository.BuildStep,
            val progress: Double,
            val message: String
        ): State()

        data class Failed(
            val step: NowPlayingBuildRepository.BuildStep,
            val message: String
        ): State()

        object Installed: State()
    }

}

class NowPlayingBuildViewModelImpl(
    private val buildRepository: NowPlayingBuildRepository
): NowPlayingBuildViewModel() {

    private val requirement = MutableStateFlow<NowPlayingRequirement>(NowPlayingRequirement.NONE)

    override val state = combine(
        buildRepository.state,
        requirement
    ) { buildState, requirement ->
        when (buildState) {
            is NowPlayingBuildRepository.State.Idle ->
                NowPlayingBuildViewModel.State.Ready(requirement, abiSupported())
            is NowPlayingBuildRepository.State.Running ->
                NowPlayingBuildViewModel.State.Running(
                    buildState.step, buildState.progress, buildState.message
                )
            is NowPlayingBuildRepository.State.Failed ->
                NowPlayingBuildViewModel.State.Failed(buildState.step, buildState.message)
            is NowPlayingBuildRepository.State.Installed ->
                NowPlayingBuildViewModel.State.Installed
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, NowPlayingBuildViewModel.State.Loading)

    override val logText = MutableStateFlow("")

    init {
        refreshRequirement()
        //Keep only the tail - a Gradle run produces far more output than a TextView should hold
        viewModelScope.launch(Dispatchers.IO) {
            val buffer = StringBuilder()
            buildRepository.log.collect { line ->
                if (buffer.isNotEmpty()) buffer.append('\n')
                buffer.append(line)
                while (buffer.length > MAX_LOG_CHARS) {
                    val cut = buffer.indexOf('\n')
                    if (cut < 0) break
                    buffer.delete(0, cut + 1)
                }
                logText.value = buffer.toString()
            }
        }
    }

    override fun onDownloadRelease() {
        buildRepository.startReleaseInstall()
    }

    override fun onBuildGenerated() {
        buildRepository.startBuild(NowPlayingInstallMethod.GENERATED_KEY)
    }

    override fun onBuildSupplied(key: NowPlayingBuildRepository.SuppliedKey) {
        buildRepository.startBuild(NowPlayingInstallMethod.SUPPLIED_KEY, key)
    }

    override fun onCancel() {
        buildRepository.cancel()
    }

    override fun onRetry() {
        buildRepository.reset()
        refreshRequirement()
    }

    override fun onDismissFailure() {
        buildRepository.reset()
        refreshRequirement()
    }

    override fun onUninstallAndRetry() {
        viewModelScope.launch {
            buildRepository.cancel()
            buildRepository.uninstallNowPlaying()
            buildRepository.reset()
            refreshRequirement()
        }
    }

    private fun refreshRequirement() {
        viewModelScope.launch {
            requirement.value = buildRepository.requirement()
        }
    }

    private fun abiSupported(): Boolean {
        val primary = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: return false
        return primary in NowPlayingBuildConfig.SUPPORTED_BUILD_ABIS
    }

    companion object {
        private const val MAX_LOG_CHARS = 24_000
    }

}

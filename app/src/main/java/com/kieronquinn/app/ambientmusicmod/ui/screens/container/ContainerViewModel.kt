package com.kieronquinn.app.ambientmusicmod.ui.screens.container

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kieronquinn.app.ambientmusicmod.components.navigation.ContainerNavigation
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.repositories.NowPlayingBuildRepository
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository
import com.kieronquinn.app.ambientmusicmod.repositories.UpdatesRepository
import com.kieronquinn.app.ambientmusicmod.ui.base.BaseContainerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

abstract class ContainerViewModel: ViewModel(), BaseContainerViewModel {

    abstract val updateAvailable: StateFlow<Boolean>

    /**
     * Result of the launch-time Now Playing check, or null while it is still running.
     * Drives the one-time prompt offering to download/build Now Playing.
     */
    abstract val nowPlayingRequirement: StateFlow<NowPlayingRequirement?>

    /** Re-runs the launch check - called whenever the container resumes. */
    abstract fun checkNowPlaying()

}

class ContainerViewModelImpl(
    private val navigation: ContainerNavigation,
    updatesRepository: UpdatesRepository,
    shardsRepository: ShardsRepository,
    private val nowPlayingBuildRepository: NowPlayingBuildRepository
): ContainerViewModel() {

    override val updateAvailable = updatesRepository.containerCheckUpdatesBus.mapLatest {
        updatesRepository.isAnyUpdateAvailable() || shardsRepository.isUpdateAvailable()
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _nowPlayingRequirement = MutableStateFlow<NowPlayingRequirement?>(null)
    override val nowPlayingRequirement: StateFlow<NowPlayingRequirement?> =
        _nowPlayingRequirement.asStateFlow()

    override fun checkNowPlaying() {
        viewModelScope.launch {
            _nowPlayingRequirement.value = try {
                nowPlayingBuildRepository.requirement()
            } catch (e: Exception) {
                //A failed check must never block the app from starting
                NowPlayingRequirement.NONE
            }
        }
    }

    override fun onBackPressed() {
        viewModelScope.launch {
            navigation.navigateBack()
        }
    }

    //No parent
    override fun onParentBackPressed(): Boolean = false

}
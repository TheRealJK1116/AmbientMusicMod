package com.kieronquinn.app.ambientmusicmod.ui.screens.container

import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.components.navigation.ContainerNavigation
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.databinding.FragmentContainerBinding
import com.kieronquinn.app.ambientmusicmod.ui.base.BaseContainerFragment
import com.kieronquinn.app.ambientmusicmod.utils.extensions.whenResumed
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

class ContainerFragment: BaseContainerFragment<FragmentContainerBinding>(FragmentContainerBinding::inflate) {

    override val viewModel by viewModel<ContainerViewModel>()
    override val navigation by inject<ContainerNavigation>()

    override val navHostFragment by lazy {
        childFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
    }

    override val bottomNavigation
        get() = binding.containerBottomNavigation
    override val appBar
        get() = binding.containerAppBar
    override val toolbar
        get() = binding.containerToolbar
    override val collapsingToolbar
        get() = binding.containerCollapsingToolbar
    override val fragment
        get() = binding.navHostFragment

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupUpdateBadge()
        setupNowPlayingPrompt()
    }

    override fun onResume() {
        super.onResume()
        viewModel.checkNowPlaying()
    }

    /**
     * One-time prompt for the launch check: if Now Playing is missing, out of date or no
     * longer matches the signer AMM recorded, offer to fix it here rather than only burying
     * the option in Advanced settings.
     *
     * [lastPrompted] stops it re-appearing every resume; it resets once the requirement
     * clears, so a genuine change (e.g. the user uninstalls Now Playing) prompts again.
     */
    private var lastPrompted: NowPlayingRequirement? = null

    private fun setupNowPlayingPrompt() {
        whenResumed {
            viewModel.nowPlayingRequirement.collect {
                handleNowPlayingRequirement(it)
            }
        }
    }

    private fun handleNowPlayingRequirement(requirement: NowPlayingRequirement?) {
        if (requirement == null || requirement == NowPlayingRequirement.NONE) {
            lastPrompted = null
            return
        }
        if (requirement == lastPrompted || !isResumed) return
        lastPrompted = requirement
        val messageRes = when (requirement) {
            NowPlayingRequirement.NOT_INSTALLED -> R.string.now_playing_build_status_not_installed
            NowPlayingRequirement.UPDATE_AVAILABLE -> R.string.now_playing_build_status_update
            NowPlayingRequirement.SIGNATURE_MISMATCH -> R.string.now_playing_build_status_mismatch
            NowPlayingRequirement.NONE -> return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.now_playing_build_title)
            .setMessage(messageRes)
            .setPositiveButton(R.string.now_playing_build_title) { _, _ ->
                lifecycleScope.launch {
                    navigation.navigate(R.id.action_global_nowPlayingBuildFragment)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setupUpdateBadge() {
        handleUpdateBadge(viewModel.updateAvailable.value)
        whenResumed {
            viewModel.updateAvailable.collect {
                handleUpdateBadge(it)
            }
        }
    }

    private fun handleUpdateBadge(isShown: Boolean) {
        bottomNavigation.getOrCreateBadge(R.id.nav_graph_updates).run {
            isVisible = isShown
        }
    }

}
package com.kieronquinn.app.ambientmusicmod.ui.screens.nowplayingbuild

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import android.content.res.ColorStateList
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingBuildConfig
import com.kieronquinn.app.ambientmusicmod.components.nowplaying.NowPlayingRequirement
import com.kieronquinn.app.ambientmusicmod.databinding.FragmentNowPlayingBuildBinding
import com.kieronquinn.app.ambientmusicmod.repositories.NowPlayingBuildRepository
import com.kieronquinn.app.ambientmusicmod.ui.base.BackAvailable
import com.kieronquinn.app.ambientmusicmod.ui.base.BoundFragment
import com.kieronquinn.app.ambientmusicmod.ui.base.ProvidesTitle
import com.kieronquinn.app.ambientmusicmod.ui.screens.nowplayingbuild.NowPlayingBuildViewModel.State
import com.kieronquinn.app.ambientmusicmod.utils.extensions.onClicked
import com.kieronquinn.app.ambientmusicmod.utils.extensions.whenResumed
import com.kieronquinn.monetcompat.extensions.views.applyMonet
import org.koin.androidx.viewmodel.ext.android.viewModel

/**
 * "Build & install Now Playing" - the screen the launch check lands on.
 *
 * Offers the three methods of the install architecture (download the prebuilt release,
 * build with the user's own keystore, build with a generated key), shows live progress and
 * the Gradle log while a run is going, and exposes cancel/retry/uninstall when it is not.
 */
class NowPlayingBuildFragment: BoundFragment<FragmentNowPlayingBuildBinding>(
    FragmentNowPlayingBuildBinding::inflate
), BackAvailable, ProvidesTitle {

    private val viewModel by viewModel<NowPlayingBuildViewModel>()

    private var pendingSuppliedKey: ByteArray? = null

    /** Tracks [NowPlayingBuildViewModel.baseApkReady] for the hint shown above the actions. */
    private var baseApkReady = false

    /** Stops the needs-`base.apk` dialog being re-shown while it is already on screen. */
    private var baseApkDialogShowing = false

    private val pickBaseApk = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) {
            //Backed out of the picker without choosing - nothing is pending any more
            viewModel.onBaseApkDismissed()
            return@registerForActivityResult
        }
        //Only the first two bytes are read: an APK is a ZIP, so "PK" rules out the HTML
        //page someone saved instead of the file itself, without loading 127 MB
        val looksLikeApk = try {
            requireContext().contentResolver.openInputStream(uri)?.use { input ->
                val magic = ByteArray(2)
                input.read(magic) == 2 &&
                    magic[0] == 'P'.code.toByte() &&
                    magic[1] == 'K'.code.toByte()
            } ?: false
        } catch (e: Exception) {
            false
        }
        if (!looksLikeApk) {
            showMessage(R.string.now_playing_build_base_apk_invalid)
            viewModel.onBaseApkDismissed()
            return@registerForActivityResult
        }
        viewModel.onBaseApkSelected(uri)
    }

    private val pickKeystore = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val bytes = try {
            requireContext().contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
        if (bytes == null || bytes.isEmpty()) {
            showMessage(R.string.now_playing_build_key_dialog_read_error)
            return@registerForActivityResult
        }
        pendingSuppliedKey = bytes
        showKeyCredentialsDialog()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupMonet()
        setupState()
        setupLog()
        setupActions()
        setupBaseApk()
    }

    private fun setupBaseApk() {
        whenResumed {
            viewModel.baseApkReady.collect { ready ->
                baseApkReady = ready
                handleState(viewModel.state.value)
            }
        }
        whenResumed {
            viewModel.needsBaseApk.collect { needed ->
                if (needed && !baseApkDialogShowing) {
                    baseApkDialogShowing = true
                    showBaseApkDialog()
                }
            }
        }
    }

    private fun showBaseApkDialog() {
        val message = buildString {
            append(getString(R.string.now_playing_build_base_apk_message))
            append("\n\n")
            append(NowPlayingBuildConfig.BASE_APK_URL)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.now_playing_build_base_apk_title)
            .setMessage(message)
            .setPositiveButton(R.string.now_playing_build_base_apk_action) { _, _ ->
                //Leave the request pending: the picker result continues the build
                pickBaseApk.launch(arrayOf("*/*"))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                viewModel.onBaseApkDismissed()
            }
            .setOnCancelListener {
                viewModel.onBaseApkDismissed()
            }
            .setOnDismissListener {
                baseApkDialogShowing = false
            }
            .show()
    }

    private fun setupMonet() = with(binding) {
        val accent = monet.getAccentColor(requireContext())
        listOf(
            nowPlayingBuildActionRelease,
            nowPlayingBuildActionSupplied,
            nowPlayingBuildActionGenerated
        ).forEach { button ->
            button.setTextColor(accent)
            button.strokeColor = ColorStateList.valueOf(accent)
        }
        nowPlayingBuildProgress.applyMonet()
    }

    private fun setupState() {
        handleState(viewModel.state.value)
        whenResumed {
            viewModel.state.collect {
                handleState(it)
            }
        }
    }

    private fun handleState(state: State) = with(binding) {
        when (state) {
            is State.Loading -> {
                nowPlayingBuildStatus.setText(R.string.now_playing_build_status_unknown)
                nowPlayingBuildSubtitle.isVisible = false
                showActions(false)
                showProgress(false)
                showButtons(cancel = false, retry = false, uninstall = false)
                showLog(false)
            }
            is State.Ready -> showReady(state)
            is State.Running -> showRunning(state)
            is State.Failed -> showFailed(state)
            is State.Installed -> {
                nowPlayingBuildStatus.setText(R.string.now_playing_build_done)
                nowPlayingBuildSubtitle.isVisible = false
                showActions(false)
                showProgress(false)
                showButtons(cancel = false, retry = false, uninstall = false)
                showLog(true)
            }
        }
    }

    private fun showReady(state: State.Ready) = with(binding) {
        nowPlayingBuildStatus.setText(statusFor(state.requirement))
        nowPlayingBuildSubtitle.isVisible = true
        nowPlayingBuildSubtitle.setText(
            if (state.abiSupported) {
                R.string.now_playing_build_action_release_content
            } else {
                R.string.now_playing_build_abi_warning
            }
        )
        showActions(true)
        showProgress(false)
        showButtons(cancel = false, retry = false, uninstall = false)
        showLog(viewModel.logText.value.isNotBlank())
    }

    private fun showRunning(state: State.Running) = with(binding) {
        nowPlayingBuildStatus.setText(stepLabel(state.step))
        nowPlayingBuildSubtitle.isVisible = true
        nowPlayingBuildSubtitle.text = state.message
        showActions(false)
        showProgress(true)
        nowPlayingBuildProgress.isIndeterminate = state.progress <= 0.0
        nowPlayingBuildProgress.progress = (state.progress * 100).toInt()
        showButtons(cancel = true, retry = false, uninstall = false)
        showLog(true)
    }

    private fun showFailed(state: State.Failed) = with(binding) {
        nowPlayingBuildStatus.setText(stepLabel(state.step))
        nowPlayingBuildSubtitle.isVisible = true
        nowPlayingBuildSubtitle.text = state.message
        showActions(true)
        showProgress(false)
        showButtons(cancel = false, retry = true, uninstall = true)
        showLog(true)
    }

    private fun statusFor(requirement: NowPlayingRequirement): Int = when (requirement) {
        NowPlayingRequirement.NOT_INSTALLED -> R.string.now_playing_build_status_not_installed
        NowPlayingRequirement.UPDATE_AVAILABLE -> R.string.now_playing_build_status_update
        NowPlayingRequirement.SIGNATURE_MISMATCH -> R.string.now_playing_build_status_mismatch
        NowPlayingRequirement.NONE -> R.string.now_playing_build_status_ok
    }

    private fun showActions(show: Boolean) = with(binding) {
        nowPlayingBuildActions.isVisible = show
        //Only meaningful on the method list - pointless once a run or a failure is on screen
        nowPlayingBuildBaseApkHint.isVisible = show && !baseApkReady
    }

    private fun showProgress(show: Boolean) {
        binding.nowPlayingBuildProgress.isVisible = show
        binding.nowPlayingBuildStep.isVisible = show
    }

    private fun showButtons(cancel: Boolean, retry: Boolean, uninstall: Boolean) = with(binding) {
        nowPlayingBuildButtons.isVisible = cancel || retry || uninstall
        nowPlayingBuildCancel.isVisible = cancel
        nowPlayingBuildRetry.isVisible = retry
        nowPlayingBuildUninstall.isVisible = uninstall
    }

    private fun showLog(show: Boolean) = with(binding) {
        nowPlayingBuildLogHeading.isVisible = show
        nowPlayingBuildLog.isVisible = show
    }

    private fun setupLog() {
        whenResumed {
            viewModel.logText.collect { text ->
                if (text.isNotBlank()) {
                    binding.nowPlayingBuildLog.text = text
                    showLog(true)
                }
            }
        }
    }

    private fun setupActions() = with(binding) {
        whenResumed {
            nowPlayingBuildActionRelease.onClicked().collect {
                viewModel.onDownloadRelease()
            }
        }
        whenResumed {
            nowPlayingBuildActionGenerated.onClicked().collect {
                viewModel.onBuildGenerated()
            }
        }
        whenResumed {
            nowPlayingBuildActionSupplied.onClicked().collect {
                pickKeystore.launch(arrayOf("*/*"))
            }
        }
        whenResumed {
            nowPlayingBuildCancel.onClicked().collect {
                viewModel.onCancel()
            }
        }
        whenResumed {
            nowPlayingBuildRetry.onClicked().collect {
                viewModel.onRetry()
            }
        }
        whenResumed {
            nowPlayingBuildUninstall.onClicked().collect {
                confirmUninstall()
            }
        }
    }

    private fun confirmUninstall() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.now_playing_build_uninstall_retry)
            .setMessage(R.string.now_playing_build_uninstall_message)
            .setPositiveButton(R.string.now_playing_build_uninstall_retry) { _, _ ->
                viewModel.onUninstallAndRetry()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showKeyCredentialsDialog() {
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        val alias = EditText(requireContext()).apply {
            hint = getString(R.string.now_playing_build_key_dialog_alias)
        }
        val storePassword = EditText(requireContext()).apply {
            hint = getString(R.string.now_playing_build_key_dialog_store_password)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val keyPassword = EditText(requireContext()).apply {
            hint = getString(R.string.now_playing_build_key_dialog_key_password)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val remember = CheckBox(requireContext()).apply {
            text = getString(R.string.now_playing_build_key_dialog_remember)
        }
        container.addView(alias)
        container.addView(storePassword)
        container.addView(keyPassword)
        container.addView(remember)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.now_playing_build_key_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.now_playing_build_key_dialog_confirm) { _, _ ->
                val bytes = pendingSuppliedKey ?: return@setPositiveButton
                viewModel.onBuildSupplied(
                    NowPlayingBuildRepository.SuppliedKey(
                        keystoreBytes = bytes,
                        alias = alias.text.toString(),
                        storePassword = storePassword.text.toString(),
                        keyPassword = keyPassword.text.toString().ifBlank {
                            storePassword.text.toString()
                        },
                        remember = remember.isChecked
                    )
                )
                pendingSuppliedKey = null
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                pendingSuppliedKey = null
            }
            .show()
    }

    private fun showMessage(@StringRes message: Int) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun stepLabel(step: NowPlayingBuildRepository.BuildStep): String {
        @StringRes val res = when (step) {
            NowPlayingBuildRepository.BuildStep.PRECHECK -> R.string.now_playing_build_step_PRECHECK
            NowPlayingBuildRepository.BuildStep.FETCH_SOURCE -> R.string.now_playing_build_step_FETCH_SOURCE
            NowPlayingBuildRepository.BuildStep.FETCH_BUILD_INPUTS -> R.string.now_playing_build_step_FETCH_BUILD_INPUTS
            NowPlayingBuildRepository.BuildStep.PROVISION_TOOLCHAIN -> R.string.now_playing_build_step_PROVISION_TOOLCHAIN
            NowPlayingBuildRepository.BuildStep.PREPARE_SIGNING_KEY -> R.string.now_playing_build_step_PREPARE_SIGNING_KEY
            NowPlayingBuildRepository.BuildStep.WRITE_CONFIG -> R.string.now_playing_build_step_WRITE_CONFIG
            NowPlayingBuildRepository.BuildStep.COMPILE -> R.string.now_playing_build_step_COMPILE
            NowPlayingBuildRepository.BuildStep.INSTALL -> R.string.now_playing_build_step_INSTALL
            NowPlayingBuildRepository.BuildStep.VERIFY -> R.string.now_playing_build_step_VERIFY
        }
        return getString(res)
    }

    override fun getTitle(): CharSequence? = getString(R.string.now_playing_build_title)

}

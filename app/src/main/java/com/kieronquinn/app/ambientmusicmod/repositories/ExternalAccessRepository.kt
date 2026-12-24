package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Intent
import android.util.Log
import com.kieronquinn.app.ambientmusicmod.repositories.RecognitionRepository.RecognitionState
import com.kieronquinn.app.ambientmusicmod.repositories.RemoteSettingsRepository.SettingsState
import com.kieronquinn.app.ambientmusicmod.service.AmbientMusicModForegroundService
import com.kieronquinn.app.ambientmusicmod.utils.extensions.firstNotNull
import com.kieronquinn.app.pixelambientmusic.model.SettingsStateChange
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/**
 * External access token check, extracted for unit testing.
 * [provided] is the "token" intent extra (null when missing); [expected] is the stored
 * access token. When the token requirement is disabled, any request is accepted.
 */
internal fun verifyExternalAccessToken(
    required: Boolean,
    expected: String?,
    provided: String?
): Boolean {
    if(!required) return true
    if(provided == null || expected == null) return false
    //Constant-time comparison to avoid a timing side-channel leaking the access token.
    return MessageDigest.isEqual(
        expected.toByteArray(Charsets.UTF_8),
        provided.toByteArray(Charsets.UTF_8)
    )
}

interface ExternalAccessRepository {

    fun onEnable(intent: Intent)
    fun onDisable(intent: Intent)
    fun onToggle(intent: Intent)
    fun onRecognise(intent: Intent, online: Boolean)

}

class ExternalAccessRepositoryImpl(
    private val settings: RemoteSettingsRepository,
    private val encryptedSettings: EncryptedSettingsRepository,
    private val recognitionRepository: RecognitionRepository
): ExternalAccessRepository {

    companion object {
        private const val EXTRA_TOKEN = "token"
    }

    private val scope = MainScope()

    override fun onEnable(intent: Intent) {
        scope.launch {
            if(!verifyTokenIfRequired(intent)) return@launch
            if(!toggleEnabled()) return@launch
            settings.commitChanges(SettingsStateChange(mainEnabled = true))
        }
    }

    override fun onDisable(intent: Intent) {
        scope.launch {
            if(!verifyTokenIfRequired(intent)) return@launch
            if(!toggleEnabled()) return@launch
            settings.commitChanges(SettingsStateChange(mainEnabled = false))
        }
    }

    override fun onToggle(intent: Intent) {
        scope.launch {
            if(!verifyTokenIfRequired(intent)) return@launch
            if(!toggleEnabled()) return@launch
            val current = isEnabled() ?: return@launch
            settings.commitChanges(SettingsStateChange(mainEnabled = !current))
        }
    }

    override fun onRecognise(intent: Intent, online: Boolean) {
        scope.launch {
            if(!verifyTokenIfRequired(intent)) return@launch
            if(!recognitionEnabled()) return@launch
            if(online){
                if(isOnDemandEnabled() != true) return@launch
                recognitionRepository.requestOnDemandRecognition()
            }else{
                recognitionRepository.requestRecognition()
            }.collect {
                if(it is RecognitionState.Recognised){
                    AmbientMusicModForegroundService.sendManualRecognition(it)
                }
            }
        }
    }

    private suspend fun isEnabled(): Boolean? {
        return withTimeoutOrNull(5000L) {
            val remote = settings.getRemoteSettings().firstNotNull()
            if(remote !is SettingsState.Available) return@withTimeoutOrNull null
            remote.mainEnabled
        } ?: run {
            Log.w("ExternalAccessRepository", "Timed out reading remote settings for external access request")
            null
        }
    }

    private suspend fun isOnDemandEnabled(): Boolean? {
        return withTimeoutOrNull(5000L) {
            val remote = settings.getRemoteSettings().firstNotNull()
            if(remote !is SettingsState.Available) return@withTimeoutOrNull null
            remote.onDemandCapable && remote.onDemandEnabled
        } ?: run {
            Log.w("ExternalAccessRepository", "Timed out reading remote settings for on-demand external access request")
            null
        }
    }

    private suspend fun verifyTokenIfRequired(intent: Intent): Boolean {
        return verifyExternalAccessToken(
            encryptedSettings.externalAccessRequireToken.get(),
            encryptedSettings.externalAccessToken.get(),
            intent.getStringExtra(EXTRA_TOKEN)
        )
    }

    private suspend fun toggleEnabled(): Boolean {
        return encryptedSettings.externalAccessEnabled.get()
                && encryptedSettings.externalAccessToggleEnabled.get()
    }

    private suspend fun recognitionEnabled(): Boolean {
        return encryptedSettings.externalAccessEnabled.get()
                && encryptedSettings.externalAccessRecognitionEnabled.get()
    }

}
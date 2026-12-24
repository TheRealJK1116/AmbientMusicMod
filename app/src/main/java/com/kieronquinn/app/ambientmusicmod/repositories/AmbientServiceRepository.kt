package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.kieronquinn.app.ambientmusicmod.PACKAGE_NAME_PAM
import com.kieronquinn.app.ambientmusicmod.utils.extensions.suspendCancellableCoroutineWithTimeout
import com.kieronquinn.app.pixelambientmusic.IRecognitionService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

interface AmbientServiceRepository {

    suspend fun getService(): IRecognitionService?

}

class AmbientServiceRepositoryImpl(
    private val context: Context
): AmbientServiceRepository {

    companion object {
        //Same timeout as RootMusicRecognitionManager - long enough for a warm bind, short
        //enough that callers fall back to their error paths instead of hanging forever
        private const val SERVICE_CONNECT_TIMEOUT = 2500L
    }

    private var service: IRecognitionService? = null
    private var serviceConnection: ServiceConnection? = null
    private val serviceLock = Mutex()

    private val serviceIntent by lazy {
        Intent("com.kieronquinn.app.pixelambientmusic.RECOGNITION_SERVICE").apply {
            `package` = PACKAGE_NAME_PAM
        }
    }

    override suspend fun getService() = serviceLock.withLock {
        if(!ApiRepository.assertCompatibility()) return@withLock null
        service?.let {
            if(!it.safePing()) return@let
            return@withLock it
        }
        //Stale or never-established connection: drop it before rebinding so connections
        //cannot stack up when the service is missing or repeatedly fails its ping
        unbindExisting()
        suspendCancellableCoroutineWithTimeout<IRecognitionService?>(
            SERVICE_CONNECT_TIMEOUT
        ) { continuation ->
            var resumed = false
            var cancelled = false
            val connection = object: ServiceConnection {
                override fun onServiceConnected(component: ComponentName, binder: IBinder) {
                    //Ignore delivery after a timeout (we have already unbound), but always
                    //refresh the cached binder so an automatic reconnect after a
                    //disconnect is picked up by the next ping
                    if(cancelled) return
                    val connected = IRecognitionService.Stub.asInterface(binder)
                    service = connected
                    serviceConnection = this
                    if(resumed) return
                    resumed = true
                    continuation.resume(connected)
                }

                override fun onServiceDisconnected(component: ComponentName) {
                    //Keep the connection registered: it can auto-reconnect, and otherwise
                    //is unbound on the next call so bindings cannot stack up
                    if(serviceConnection === this) {
                        service = null
                    }
                }
            }
            serviceConnection = connection
            val bound = try {
                context.bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
            } catch (e: Exception) {
                //bindService throws SecurityException when NowPlaying still declares
                //ACCESS_SERVICE signature-only and the two apps are signed differently,
                //and IllegalArgumentException when the service is missing or not
                //exported. The contract of this function is a *nullable* service and
                //every caller already has a path for null, so degrade to unbound rather
                //than letting the exception reach an unguarded coroutine - this is what
                //crashed AMM shortly after launch via DeviceConfigRepository.sendInitial.
                Log.w("AmbientServiceRepository", "Could not bind to Now Playing", e)
                false
            }
            if(!bound) {
                //No matching service (PAM missing or disabled): fail fast rather than
                //leave the caller suspended while holding serviceLock forever
                resumed = true
                serviceConnection = null
                continuation.resume(null)
            }
            continuation.invokeOnCancellation {
                //Timed out waiting for the connection - unbind so it cannot leak. A late
                //onServiceConnected is ignored via the cancelled flag; if it races through
                //the resulting binder still pings or fails normally on the next call.
                cancelled = true
                if(serviceConnection === connection) {
                    serviceConnection = null
                }
                unbindQuietly(connection)
            }
        }
    }

    private fun unbindExisting() {
        serviceConnection?.let {
            unbindQuietly(it)
        }
        serviceConnection = null
    }

    private fun unbindQuietly(connection: ServiceConnection) {
        try {
            context.unbindService(connection)
        } catch (e: IllegalArgumentException) {
            //Never bound, already unbound, or already disconnected
        }
    }

    private fun IRecognitionService.safePing(): Boolean {
        return try {
            ping()
        }catch (e: RemoteException){
            false
        }
    }

}

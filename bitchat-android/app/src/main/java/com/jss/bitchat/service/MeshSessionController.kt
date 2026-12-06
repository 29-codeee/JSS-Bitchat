package com.jss.bitchat.service

import android.content.Context
import com.jss.bitchat.core.bluetooth.BleMeshEngine
import com.jss.bitchat.core.bluetooth.BlePermissions
import com.jss.bitchat.core.identity.FixedLocalPeerIdentity
import com.jss.bitchat.core.identity.LocalIdentityStore
import com.jss.bitchat.core.mesh.PeerId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Observable lifecycle of the app-wide BLE mesh session.
 *
 * Unlike the old ViewModel-owned engine, this session is application-scoped so
 * the foreground service can keep the mesh alive while no screen is visible.
 */
sealed interface MeshSessionState {
    data object Stopped : MeshSessionState
    data object Starting : MeshSessionState
    data class Running(
        val localPeerId: PeerId,
        val readyPeers: Set<PeerId>
    ) : MeshSessionState

    data class Failed(val reason: String) : MeshSessionState
}

/**
 * Owns the single [BleMeshEngine] instance for the application.
 *
 * [start] is idempotent and refuses to start BLE until every required runtime
 * permission is granted. [stop] is idempotent and safe to call from service
 * teardown.
 */
@Singleton
class MeshSessionController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val identityStore: LocalIdentityStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<MeshSessionState>(MeshSessionState.Stopped)
    val state: StateFlow<MeshSessionState> = _state.asStateFlow()

    private var engine: BleMeshEngine? = null
    private var linkJob: Job? = null

    suspend fun start(): Boolean = mutex.withLock {
        if (engine != null) {
            true
        } else {
            startLocked()
        }
    }

    suspend fun stop() = mutex.withLock {
        stopLocked()
    }

    private suspend fun startLocked(): Boolean {
        if (!BlePermissions.hasAllPermissions(context)) {
            _state.value = MeshSessionState.Failed("Missing BLE runtime permissions")
            return false
        }

        _state.value = MeshSessionState.Starting

        val peerId = try {
            identityStore.getOrCreate()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.value = MeshSessionState.Failed(
                "Could not load the local identity: " +
                    (error.message ?: error.javaClass.simpleName)
            )
            return false
        }

        val newEngine = BleMeshEngine(
            context = context.applicationContext,
            identity = FixedLocalPeerIdentity(peerId)
        )

        return try {
            val started = withContext(Dispatchers.Default) { newEngine.start() }
            if (!started) {
                newEngine.stop()
                _state.value = MeshSessionState.Failed(
                    "Could not start BLE. Check Bluetooth, nearby-device permissions, " +
                        "and advertising support."
                )
                false
            } else {
                engine = newEngine
                _state.value = MeshSessionState.Running(peerId, newEngine.readyPeers())
                linkJob = scope.launch {
                    newEngine.connectionManager.linkEvents.collect {
                        val current = engine ?: return@collect
                        val currentState = _state.value
                        if (currentState is MeshSessionState.Running) {
                            _state.value = currentState.copy(
                                readyPeers = current.readyPeers()
                            )
                        }
                    }
                }
                true
            }
        } catch (error: CancellationException) {
            newEngine.stop()
            throw error
        } catch (error: Exception) {
            newEngine.stop()
            _state.value = MeshSessionState.Failed(
                "BLE mesh start failed: " + (error.message ?: error.javaClass.simpleName)
            )
            false
        }
    }

    private fun stopLocked() {
        linkJob?.cancel()
        linkJob = null
        engine?.stop()
        engine = null
        _state.value = MeshSessionState.Stopped
    }
}

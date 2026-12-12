package com.jss.bitchat.service

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.jss.bitchat.core.bluetooth.BleMeshEngine
import com.jss.bitchat.core.bluetooth.BlePermissions
import com.jss.bitchat.core.identity.FixedLocalPeerIdentity
import com.jss.bitchat.core.identity.LocalIdentityStore
import com.jss.bitchat.core.mesh.ByteArrayKey
import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.ProtocolLimits
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
 * Owns the single [BleMeshEngine] instance for the application and bridges its
 * router/link streams and send operations to the repository layer.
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

    private val _meshEvents = MutableSharedFlow<MeshEvent>(extraBufferCapacity = 256)
    val meshEvents: SharedFlow<MeshEvent> = _meshEvents.asSharedFlow()

    private val _linkEvents = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 128)
    val linkEvents: SharedFlow<LinkEvent> = _linkEvents.asSharedFlow()

    @Volatile
    private var engine: BleMeshEngine? = null
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var highThroughputMode: Boolean = false
    private var linkJob: Job? = null
    private var routerEventJob: Job? = null

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                scope.launch {
                    mutex.withLock {
                        if (engine != null || _state.value is MeshSessionState.Starting) {
                            stopLocked()
                        }
                    }
                }
            }
        }
    }

    init {
        runCatching {
            context.registerReceiver(
                bluetoothStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            )
        }
    }

    fun isBluetoothEnabled(): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return try {
            manager?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    suspend fun getOrCreateLocalPeerId(): PeerId = identityStore.getOrCreate()

    fun readyPeers(): Set<PeerId> = engine?.readyPeers().orEmpty()

    fun maxOutboundQueueDepth(): Int = engine?.maxOutboundQueueDepth() ?: 0

    fun isAppInForeground(): Boolean = appInForeground

    fun isRunning(): Boolean = _state.value is MeshSessionState.Running

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        engine?.setAppInForeground(inForeground)
    }

    fun setHighThroughputMode(enabled: Boolean) {
        highThroughputMode = enabled
        engine?.setHighThroughputMode(enabled)
    }

    suspend fun sendMessage(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey? {
        val current = engine ?: return null
        return current.sendMessage(destination, payload, ttl)
    }

    suspend fun sendBroadcast(
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey? {
        val current = engine ?: return null
        return current.sendBroadcast(payload, ttl)
    }

    suspend fun sendControl(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey? {
        val current = engine ?: return null
        return current.sendControl(destination, payload, ttl)
    }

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
        if (!isBluetoothEnabled()) {
            _state.value = MeshSessionState.Failed("Bluetooth is turned off. Turn on Bluetooth to start the mesh.")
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
        newEngine.setAppInForeground(appInForeground)
        newEngine.setHighThroughputMode(highThroughputMode)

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
                    newEngine.connectionManager.linkEvents.collect { event ->
                        _linkEvents.emit(event)
                        val current = engine ?: return@collect
                        val currentState = _state.value
                        if (currentState is MeshSessionState.Running) {
                            _state.value = currentState.copy(
                                readyPeers = current.readyPeers()
                            )
                        }
                    }
                }
                routerEventJob = scope.launch {
                    newEngine.router.events.collect { event ->
                        _meshEvents.emit(event)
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
        routerEventJob?.cancel()
        routerEventJob = null
        engine?.stop()
        engine = null
        _state.value = MeshSessionState.Stopped
    }
}

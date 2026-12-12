package com.jss.bitchat.core.bluetooth

import android.content.Context
import com.jss.bitchat.core.identity.LocalPeerIdentity
import com.jss.bitchat.core.mesh.AckManager
import com.jss.bitchat.core.mesh.ByteArrayKey
import com.jss.bitchat.core.mesh.MeshRouter
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.mesh.RetryPolicy
import com.jss.bitchat.core.protocol.ProtocolLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Composition root for the BLE-backed mesh networking engine.
 *
 * This is the intended entry point for the app/service layer: it owns the BLE
 * connection manager, the [BlePacketTransport] adapter, and the platform-
 * independent [MeshRouter]. UI and persistence should depend on this facade,
 * never on BluetoothGatt or BluetoothDevice.
 */
class BleMeshEngine(
    context: Context,
    val identity: LocalPeerIdentity,
    externalScope: CoroutineScope? = null
) {
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ownsScope = externalScope == null

    val connectionManager: BleConnectionManager =
        BleConnectionManager.create(context, identity, scope)

    val transport: BlePacketTransport = BlePacketTransport(connectionManager)

    val router: MeshRouter = MeshRouter(
        localPeerId = identity.peerId,
        transport = transport,
        ackManager = AckManager(localPeerId = identity.peerId, maxRetries = 5),
        retryPolicy = RetryPolicy(initialDelayMs = 2_500L, maxDelayMs = 15_000L),
        linkSendMaxAttempts = 4,
        linkSendBackoff = RetryPolicy(initialDelayMs = 300L, maxDelayMs = 2_500L),
        scope = scope
    )

    val localPeerId: PeerId
        get() = identity.peerId

    fun start(): Boolean {
        // Start receiving before BLE can deliver frames, otherwise an early
        // inbound frame could be emitted before the router subscribes.
        router.start()
        val started = connectionManager.start()
        if (!started) {
            router.stop()
        }
        return started
    }

    fun stop() {
        router.stop()
        connectionManager.stop()
        if (ownsScope) {
            scope.cancel()
        }
    }

    fun readyPeers(): Set<PeerId> = transport.connectedPeers()

    fun maxOutboundQueueDepth(): Int {
        val peers = transport.connectedPeers()
        if (peers.isEmpty()) return 0
        return peers.maxOf { peer -> router.forwardingQueue.queueSize(peer) }
    }

    fun setAppInForeground(inForeground: Boolean) {
        connectionManager.setAppInForeground(inForeground)
    }

    fun setHighThroughputMode(enabled: Boolean) {
        connectionManager.setHighThroughputMode(enabled)
    }

    suspend fun sendMessage(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        return router.sendMessage(destination, payload, ttl)
    }

    suspend fun sendText(destination: PeerId, text: String): ByteArrayKey {
        return sendMessage(destination, text.toByteArray(Charsets.UTF_8))
    }

    /**
     * Sends a broadcast DATA message to every reachable peer.
     *
     * Broadcasts are delivered once per receiver, are not ACKed, and are not
     * retried end-to-end.
     */
    suspend fun sendBroadcast(
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        return router.sendBroadcast(payload, ttl)
    }

    suspend fun sendBroadcastText(text: String): ByteArrayKey {
        return sendBroadcast(text.toByteArray(Charsets.UTF_8))
    }

    suspend fun sendControl(
        destination: PeerId,
        payload: ByteArray,
        ttl: Int = ProtocolLimits.INITIAL_TTL
    ): ByteArrayKey {
        return router.sendControl(destination, payload, ttl)
    }
}

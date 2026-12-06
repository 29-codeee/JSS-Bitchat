package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.PacketTransport
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.mesh.ReceivedFrame
import com.jss.bitchat.core.mesh.SendResult
import kotlinx.coroutines.flow.Flow

/**
 * Adapts [BleConnectionManager] to the platform-independent [PacketTransport]
 * contract consumed by [com.jss.bitchat.core.mesh.MeshRouter].
 *
 * `send` means the local BLE transport accepted the complete frame; it does not
 * mean the remote application received it. End-to-end delivery is confirmed by
 * the mesh-layer ACK.
 */
class BlePacketTransport(
    private val manager: BleConnectionManager
) : PacketTransport {

    override val receivedFrames: Flow<ReceivedFrame> = manager.receivedFrames
    override val linkEvents: Flow<LinkEvent> = manager.linkEvents

    override suspend fun send(peerId: PeerId, frame: ByteArray): SendResult {
        return manager.send(peerId, frame)
    }

    override fun connectedPeers(): Set<PeerId> {
        return manager.readyPeers()
    }
}

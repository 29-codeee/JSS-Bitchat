package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshPacket
import com.jss.bitchat.core.protocol.PacketCodec
import com.jss.bitchat.core.protocol.PacketIdGenerator
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.ProtocolLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-level vertical slice: handshake negotiation -> READY -> fragmented mesh
 * packet -> reassembly -> decode, all at the minimum handshake MTU.
 */
class BleLinkFlowTest {

    private val peerA = PeerId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val peerB = PeerId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

    @Test
    fun `two handshaken sessions exchange and reassemble a mesh packet at MTU 30`() {
        val handshakeA = BleHandshake(peerId = peerA)
        val handshakeB = BleHandshake(peerId = peerB)

        val central = BleLinkSession(handshakeA, BleLinkRole.CENTRAL, "AA")
        val peripheral = BleLinkSession(handshakeB, BleLinkRole.PERIPHERAL, "BB")

        for (session in listOf(central, peripheral)) {
            session.markConnecting()
            session.onConnected()
            session.onMtuChanged(BleLinkSession.MIN_HANDSHAKE_MTU)
        }

        val centralBytes = central.beginHandshake().getOrThrow()
        val peripheralResult = peripheral.onRemoteHandshake(centralBytes)
        assertTrue(peripheralResult is HandshakeNegotiationResult.Compatible)
        assertEquals(BleLinkState.READY, peripheral.state)
        assertEquals(peerA, peripheral.remotePeerId)

        val centralResult = central.onRemoteHandshake(handshakeB.toByteArray())
        assertTrue(centralResult is HandshakeNegotiationResult.Compatible)
        assertEquals(BleLinkState.READY, central.state)
        assertEquals(peerB, central.remotePeerId)

        assertEquals(27, central.usableAttPayloadBytes())

        val idGenerator = PacketIdGenerator()
        val packet = MeshPacket(
            protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
            packetId = idGenerator.generateId(),
            messageId = idGenerator.generateId(),
            sourceId = peerA.toByteArray(),
            destinationId = peerB.toByteArray(),
            packetType = PacketType.DATA,
            ttl = ProtocolLimits.INITIAL_TTL,
            sequenceNumber = 7L,
            payload = "handshake, then fragmented data at MTU 30".toByteArray()
        )
        val codec = PacketCodec()
        val encoded = codec.encode(packet)

        val fragments = FrameFragmenter().fragment(
            logicalFrame = encoded,
            usableAttPayloadBytes = central.usableAttPayloadBytes()
        )
        assertTrue(fragments.size > 1)

        val reassembler = FrameReassembler()
        var last: ReassemblyResult? = null
        for (fragment in fragments) {
            assertTrue(fragment.size <= 27)
            last = reassembler.onFragmentReceived(peerA, fragment)
        }

        assertTrue(last is ReassemblyResult.Complete)
        val assembled = (last as ReassemblyResult.Complete).frame
        assertEquals(packet, codec.decode(assembled))
    }
}

package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.identity.InMemoryLocalPeerIdentity
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.ProtocolLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleLinkSessionTest {

    private val peerA = PeerId("11111111111111111111111111111111")
    private val peerB = PeerId("22222222222222222222222222222222")
    private val address = "AA:BB:CC:DD:EE:FF"

    private fun localHandshake(peerId: PeerId = peerA, maxSize: Int = 4096) = BleHandshake(
        peerId = peerId,
        maxLogicalPacketSize = maxSize,
        protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
        framingVersion = BleFramingConstants.FRAMING_VERSION.toInt() and 0xFF
    )

    private fun connectedSession(
        local: BleHandshake = localHandshake(),
        mtu: Int = 247
    ): BleLinkSession {
        val session = BleLinkSession(
            localHandshake = local,
            role = BleLinkRole.CENTRAL,
            remoteAddress = address
        )
        session.markConnecting()
        session.onConnected()
        session.onMtuChanged(mtu)
        return session
    }

    @Test
    fun `compatible handshake moves the link to READY and negotiates the smaller packet size`() {
        val local = localHandshake(maxSize = 4096)
        val session = connectedSession(local)

        val localBytes = session.beginHandshake().getOrThrow()
        assertEquals(BleHandshake.WIRE_SIZE_BYTES, localBytes.size)
        assertEquals(BleLinkState.HANDSHAKING, session.state)

        val remote = localHandshake(peerId = peerB, maxSize = 2048)
        val result = session.onRemoteHandshake(remote.toByteArray())

        assertTrue(result is HandshakeNegotiationResult.Compatible)
        assertEquals(BleLinkState.READY, session.state)
        assertEquals(peerB, session.remotePeerId)
        assertNotNull(session.remoteHandshake)
        assertEquals(2048, session.negotiatedMaxPacketSize)
        assertEquals(244, session.usableAttPayloadBytes())
    }

    @Test
    fun `handshake is refused when MTU cannot carry 27 bytes and link becomes FAILED`() {
        val session = connectedSession(mtu = BleLinkSession.DEFAULT_ATT_MTU)

        val result = session.beginHandshake()

        assertTrue(result.isFailure)
        assertEquals(BleLinkState.FAILED, session.state)
        assertTrue(session.failureReason.orEmpty().contains("MTU"))
        assertEquals(20, session.usableAttPayloadBytes())
    }

    @Test
    fun `minimum handshake MTU is exactly 30 and yields 27 usable bytes`() {
        val session = connectedSession(mtu = BleLinkSession.MIN_HANDSHAKE_MTU)

        assertEquals(30, BleLinkSession.MIN_HANDSHAKE_MTU)
        assertTrue(session.beginHandshake().isSuccess)
        assertEquals(27, session.usableAttPayloadBytes())
    }

    @Test
    fun `self connection is rejected and fails the link`() {
        val session = connectedSession()
        session.beginHandshake().getOrThrow()

        val result = session.onRemoteHandshake(localHandshake(peerId = peerA).toByteArray())

        assertTrue(result is HandshakeNegotiationResult.Incompatible)
        assertEquals(BleLinkState.FAILED, session.state)
        assertTrue(session.failureReason.orEmpty().contains("Self-connection"))
    }

    @Test
    fun `handshake cannot begin before the GATT connection is established`() {
        val session = BleLinkSession(
            localHandshake = localHandshake(),
            role = BleLinkRole.CENTRAL,
            remoteAddress = address
        )

        assertTrue(session.beginHandshake().isFailure)
        assertEquals(BleLinkState.DISCOVERED, session.state)
    }

    @Test
    fun `remote handshake before connection fails the link`() {
        val session = BleLinkSession(
            localHandshake = localHandshake(),
            role = BleLinkRole.PERIPHERAL,
            remoteAddress = address
        )

        val result = session.onRemoteHandshake(localHandshake(peerId = peerB).toByteArray())

        assertTrue(result is HandshakeNegotiationResult.Incompatible)
        assertEquals(BleLinkState.FAILED, session.state)
    }

    @Test
    fun `disconnect after READY preserves negotiated identity but marks link disconnected`() {
        val session = connectedSession()
        session.beginHandshake().getOrThrow()
        session.onRemoteHandshake(localHandshake(peerId = peerB).toByteArray())

        session.onDisconnected("peer left")

        assertEquals(BleLinkState.DISCONNECTED, session.state)
        assertEquals(peerB, session.remotePeerId)
        assertEquals(peerB, session.remoteHandshake?.peerId)
        assertEquals("peer left", session.failureReason)
    }

    @Test
    fun `android 14 MTU 517 is capped at 512-byte GATT attribute value limit`() {
        val session = connectedSession(mtu = 517)
        assertEquals(512, session.usableAttPayloadBytes())
    }

    @Test
    fun `in-memory identity generates a valid 32-character hexadecimal PeerId`() {
        val identity = InMemoryLocalPeerIdentity()
        assertEquals(32, identity.peerId.value.length)
        assertTrue(identity.peerId.value.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

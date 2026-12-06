package com.jss.bitchat.core.mesh

import com.jss.bitchat.core.protocol.MeshPacket
import com.jss.bitchat.core.protocol.PacketCodec
import com.jss.bitchat.core.protocol.PacketIdGenerator
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.ProtocolLimits
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshRetryTest {

    private val local = PeerId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val remote = PeerId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

    private class RecordingTransport(
        private val peers: Set<PeerId>
    ) : PacketTransport {
        val sent = mutableListOf<Pair<PeerId, ByteArray>>()

        override val receivedFrames = MutableSharedFlow<ReceivedFrame>(extraBufferCapacity = 16)
        override val linkEvents = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 16)

        override suspend fun send(peerId: PeerId, frame: ByteArray): SendResult {
            sent += peerId to frame.copyOf()
            return SendResult.Accepted
        }

        override fun connectedPeers(): Set<PeerId> = peers
    }

    @Test
    fun `automatic retries use fresh packet ids and fail after the attempt bound`() = runTest {
        val transport = RecordingTransport(setOf(remote))
        val codec = PacketCodec()
        val router = MeshRouter(
            localPeerId = local,
            transport = transport,
            ackManager = AckManager(local, PacketIdGenerator(), maxRetries = 3),
            retryPolicy = RetryPolicy(
                initialDelayMs = 1_000L,
                maxDelayMs = 10_000L,
                multiplier = 2.0,
                jitterRatio = 0.0
            ),
            scope = this
        )
        val events = mutableListOf<MeshEvent>()
        val eventJob = launch { router.events.collect { events.add(it) } }

        try {
            val messageId = router.sendMessage(remote, byteArrayOf(1, 2, 3))
            runCurrent()
            assertEquals(1, transport.sent.size)
            val firstPacket = codec.decode(transport.sent[0].second)

            advanceTimeBy(1_001L)
            runCurrent()
            assertEquals(2, transport.sent.size)
            val secondPacket = codec.decode(transport.sent[1].second)
            assertEquals(messageId, secondPacket.messageId.asKey())
            assertNotEquals(firstPacket.packetId.asKey(), secondPacket.packetId.asKey())

            advanceTimeBy(2_001L)
            runCurrent()
            assertEquals(3, transport.sent.size)

            advanceTimeBy(4_001L)
            runCurrent()
            assertEquals(3, transport.sent.size)

            val failure = events.filterIsInstance<MeshEvent.MessageDeliveryFailed>().single()
            assertEquals(messageId, failure.messageId)
            assertEquals(remote, failure.destination)
        } finally {
            router.stop()
            eventJob.cancel()
        }
    }

    @Test
    fun `end to end ack cancels scheduled retries`() = runTest {
        val transport = RecordingTransport(setOf(remote))
        val router = MeshRouter(
            localPeerId = local,
            transport = transport,
            ackManager = AckManager(local, PacketIdGenerator(), maxRetries = 3),
            retryPolicy = RetryPolicy(
                initialDelayMs = 1_000L,
                maxDelayMs = 10_000L,
                multiplier = 2.0,
                jitterRatio = 0.0
            ),
            scope = this
        )
        val events = mutableListOf<MeshEvent>()
        val eventJob = launch { router.events.collect { events.add(it) } }

        try {
            val messageId = router.sendMessage(remote, byteArrayOf(9))
            runCurrent()

            val ack = MeshPacket(
                protocolVersion = ProtocolLimits.PROTOCOL_VERSION,
                packetId = PacketIdGenerator().generateId(),
                messageId = messageId.bytes,
                sourceId = remote.toByteArray(),
                destinationId = local.toByteArray(),
                packetType = PacketType.ACK,
                ttl = ProtocolLimits.INITIAL_TTL,
                sequenceNumber = 0L,
                payload = AckPayload(
                    acknowledgedMessageId = messageId.bytes,
                    status = AckPayload.STATUS_SUCCESS,
                    acknowledgingNodeId = remote.toByteArray()
                ).toByteArray()
            )
            router.handlePacket(ack, ingressPeer = remote)
            runCurrent()

            assertEquals(1, events.filterIsInstance<MeshEvent.EndToEndAckReceived>().size)

            advanceTimeBy(20_000L)
            runCurrent()

            assertEquals(1, transport.sent.size)
            assertTrue(events.none { it is MeshEvent.MessageDeliveryFailed })
        } finally {
            router.stop()
            eventJob.cancel()
        }
    }

    @Test
    fun `stop cancels scheduled retries before they run`() = runTest {
        val transport = RecordingTransport(setOf(remote))
        val router = MeshRouter(
            localPeerId = local,
            transport = transport,
            ackManager = AckManager(local, PacketIdGenerator(), maxRetries = 3),
            retryPolicy = RetryPolicy(
                initialDelayMs = 1_000L,
                maxDelayMs = 10_000L,
                multiplier = 2.0,
                jitterRatio = 0.0
            ),
            scope = this
        )

        try {
            router.sendMessage(remote, byteArrayOf(1))
            runCurrent()
            assertEquals(1, transport.sent.size)

            router.stop()
            advanceTimeBy(20_000L)
            runCurrent()

            assertEquals(1, transport.sent.size)
        } finally {
            router.stop()
        }
    }
}

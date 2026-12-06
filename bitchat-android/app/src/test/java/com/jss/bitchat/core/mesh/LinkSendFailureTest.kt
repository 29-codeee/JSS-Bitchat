package com.jss.bitchat.core.mesh

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkSendFailureTest {

    private val local = PeerId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val remote = PeerId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

    private class FlakyTransport(
        private val peer: PeerId,
        private val failuresBeforeSuccess: Int
    ) : PacketTransport {
        val attempts = mutableListOf<ByteArray>()
        var successes = 0

        override val receivedFrames = MutableSharedFlow<ReceivedFrame>(extraBufferCapacity = 4)
        override val linkEvents = MutableSharedFlow<LinkEvent>(extraBufferCapacity = 4)

        override suspend fun send(peerId: PeerId, frame: ByteArray): SendResult {
            attempts += frame.copyOf()
            return if (attempts.size <= failuresBeforeSuccess) {
                SendResult.Rejected("simulated link failure")
            } else {
                successes++
                SendResult.Accepted
            }
        }

        override fun connectedPeers(): Set<PeerId> = setOf(peer)
    }

    private fun router(
        transport: PacketTransport,
        scope: kotlinx.coroutines.CoroutineScope
    ): MeshRouter = MeshRouter(
        localPeerId = local,
        transport = transport,
        retryPolicy = RetryPolicy(
            initialDelayMs = 60_000L,
            maxDelayMs = 60_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        ),
        linkSendBackoff = RetryPolicy(
            initialDelayMs = 100L,
            maxDelayMs = 1_000L,
            multiplier = 2.0,
            jitterRatio = 0.0
        ),
        scope = scope
    )

    @Test
    fun `rejected link sends are requeued with backoff until accepted`() = runTest {
        val transport = FlakyTransport(remote, failuresBeforeSuccess = 2)
        val meshRouter = router(transport, this)

        try {
            meshRouter.sendMessage(remote, byteArrayOf(1, 2, 3))
            runCurrent()
            assertEquals(1, transport.attempts.size)

            advanceTimeBy(101L)
            runCurrent()
            assertEquals(2, transport.attempts.size)

            advanceTimeBy(201L)
            runCurrent()
            assertEquals(3, transport.attempts.size)
            assertEquals(1, transport.successes)
            assertEquals(0, meshRouter.forwardingQueue.queueSize(remote))
        } finally {
            meshRouter.stop()
        }
    }

    @Test
    fun `exhausted link sends emit LinkSendFailed and drop the frame`() = runTest {
        val transport = FlakyTransport(remote, failuresBeforeSuccess = Int.MAX_VALUE)
        val meshRouter = router(transport, this)
        val events = mutableListOf<MeshEvent>()
        val eventJob = launch { meshRouter.events.collect { events.add(it) } }

        try {
            meshRouter.sendMessage(remote, byteArrayOf(9))
            runCurrent()

            advanceTimeBy(101L)
            runCurrent()

            advanceTimeBy(201L)
            runCurrent()

            val failure = events.filterIsInstance<MeshEvent.LinkSendFailed>().single()
            assertEquals(remote, failure.targetPeer)
            assertEquals(3, failure.attempts)
            assertEquals(3, transport.attempts.size)
            assertEquals(0, meshRouter.forwardingQueue.queueSize(remote))
        } finally {
            meshRouter.stop()
            eventJob.cancel()
        }
    }
}

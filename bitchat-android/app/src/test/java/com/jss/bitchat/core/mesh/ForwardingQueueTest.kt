package com.jss.bitchat.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardingQueueTest {

    private val peerA = PeerId("11111111111111111111111111111111")
    private val peerB = PeerId("22222222222222222222222222222222")

    @Test
    fun `enqueues and polls in FIFO order`() {
        val queue = ForwardingQueue(maxQueueSize = 10)
        val frame1 = byteArrayOf(1, 2)
        val frame2 = byteArrayOf(3, 4)

        assertTrue(queue.enqueue(peerA, frame1))
        assertTrue(queue.enqueue(peerA, frame2))
        assertEquals(2, queue.queueSize(peerA))

        val polled1 = queue.poll(peerA)
        assertTrue(frame1.contentEquals(polled1))

        val polled2 = queue.poll(peerA)
        assertTrue(frame2.contentEquals(polled2))

        assertNull(queue.poll(peerA))
        assertEquals(0, queue.queueSize(peerA))
    }

    @Test
    fun `rejects frames when queue capacity is reached`() {
        val queue = ForwardingQueue(maxQueueSize = 3)

        assertTrue(queue.enqueue(peerA, byteArrayOf(1)))
        assertTrue(queue.enqueue(peerA, byteArrayOf(2)))
        assertTrue(queue.enqueue(peerA, byteArrayOf(3)))

        // 4th frame must be rejected
        assertFalse(queue.enqueue(peerA, byteArrayOf(4)))
        assertEquals(3, queue.queueSize(peerA))

        // PeerB queue should be unaffected
        assertTrue(queue.enqueue(peerB, byteArrayOf(10)))
        assertEquals(1, queue.queueSize(peerB))
    }

    @Test
    fun `clearing a peer leaves the queue usable for later frames`() {
        val queue = ForwardingQueue(maxQueueSize = 2)
        assertTrue(queue.enqueue(peerA, byteArrayOf(1)))
        assertEquals(1, queue.queueSize(peerA))

        queue.clearPeer(peerA)
        assertEquals(0, queue.queueSize(peerA))

        assertTrue(queue.enqueue(peerA, byteArrayOf(2)))
        assertEquals(1, queue.queueSize(peerA))
        assertTrue(queue.poll(peerA)!!.contentEquals(byteArrayOf(2)))
        assertEquals(0, queue.queueSize(peerA))
    }

    @Test
    fun `pollEntry preserves packet metadata`() {
        val queue = ForwardingQueue(maxQueueSize = 2)
        val packetId = PeerId("33333333333333333333333333333333").toByteArray().asKey()
        val messageId = PeerId("44444444444444444444444444444444").toByteArray().asKey()
        val entry = QueuedFrame(
            frame = byteArrayOf(7, 8),
            packetId = packetId,
            messageId = messageId,
            attempts = 2
        )

        assertTrue(queue.enqueue(peerA, entry))
        val polled = queue.pollEntry(peerA)!!

        assertEquals(packetId, polled.packetId)
        assertEquals(messageId, polled.messageId)
        assertEquals(2, polled.attempts)
        assertTrue(byteArrayOf(7, 8).contentEquals(polled.frame))
    }

    @Test
    fun `requeueFront restores a failed frame ahead of newer frames`() {
        val queue = ForwardingQueue(maxQueueSize = 4)
        val failed = QueuedFrame(byteArrayOf(1), ByteArrayKey(byteArrayOf(1)), ByteArrayKey(byteArrayOf(1)))
        val newer = QueuedFrame(byteArrayOf(2), ByteArrayKey(byteArrayOf(2)), ByteArrayKey(byteArrayOf(2)))

        assertTrue(queue.enqueue(peerA, failed))
        val polled = queue.pollEntry(peerA)!!
        assertTrue(queue.enqueue(peerA, newer))
        assertTrue(queue.requeueFront(peerA, polled.copy(attempts = 2)))

        val first = queue.pollEntry(peerA)!!
        assertEquals(2, first.attempts)
        assertEquals(1, first.frame.single().toInt())

        val second = queue.pollEntry(peerA)!!
        assertEquals(2, second.frame.single().toInt())
    }
}


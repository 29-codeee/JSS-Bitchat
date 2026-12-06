package com.jss.bitchat.core.mesh

import java.util.ArrayDeque

/**
 * One encoded frame waiting for a specific peer's link.
 *
 * The router keeps the packet/message identifiers so that a link-level failure
 * can be reported without decoding the frame again, and so queue diagnostics
 * remain useful after the frame is no longer in the packet object graph.
 */
data class QueuedFrame(
    val frame: ByteArray,
    val packetId: ByteArrayKey,
    val messageId: ByteArrayKey,
    val attempts: Int = 1
)

/**
 * Bounded FIFO outbound queue manager for peer packet transmission.
 *
 * A single internal lock guards every queue. Per-peer lock objects used to be
 * removed while still held, which allowed a thread that had already fetched a
 * lock to race with a new lock instance and corrupt the queue. The queues are
 * small and operations are short, so one monitor is simpler and safe.
 *
 * The queue only stages frames; [MeshRouter] owns the worker that drains it.
 * That separation keeps a slow or failing link from blocking packet reception
 * while still applying a hard per-peer memory bound.
 *
 * @param maxQueueSize Maximum frames queued per peer (default 64 per docs/networking/engine-guide/03-packet-protocol.md).
 */
class ForwardingQueue(
    private val maxQueueSize: Int = 64
) {
    private val lock = Any()
    private val queues = HashMap<PeerId, ArrayDeque<QueuedFrame>>()

    /**
     * Enqueues a raw frame for [peerId].
     *
     * This overload exists for diagnostics and tests that do not have packet
     * metadata. Router traffic should use [enqueue] with a [QueuedFrame].
     *
     * @return true if enqueued, false if queue is full (frame dropped/rejected).
     */
    fun enqueue(peerId: PeerId, frame: ByteArray): Boolean {
        return enqueue(peerId, QueuedFrame(frame, EMPTY_KEY, EMPTY_KEY))
    }

    /**
     * Enqueues a frame carrying packet metadata for [peerId].
     *
     * @return true if enqueued, false if queue is full (frame dropped/rejected).
     */
    fun enqueue(peerId: PeerId, entry: QueuedFrame): Boolean {
        synchronized(lock) {
            val q = queues.getOrPut(peerId) { ArrayDeque() }
            if (q.size >= maxQueueSize) {
                return false
            }
            q.addLast(entry)
            return true
        }
    }

    /**
     * Puts [entry] back at the head of the queue after a link-level failure.
     *
     * @return true if requeued, false if the queue is already at capacity.
     */
    fun requeueFront(peerId: PeerId, entry: QueuedFrame): Boolean {
        synchronized(lock) {
            val q = queues.getOrPut(peerId) { ArrayDeque() }
            if (q.size >= maxQueueSize) {
                return false
            }
            q.addFirst(entry)
            return true
        }
    }

    /**
     * Polls the next frame queued for [peerId].
     */
    fun poll(peerId: PeerId): ByteArray? = pollEntry(peerId)?.frame

    /**
     * Polls the next queued frame together with its packet metadata.
     */
    fun pollEntry(peerId: PeerId): QueuedFrame? {
        synchronized(lock) {
            val q = queues[peerId] ?: return null
            val item = q.pollFirst()
            if (q.isEmpty()) {
                queues.remove(peerId)
            }
            return item
        }
    }

    /**
     * Returns current queue depth for [peerId].
     */
    fun queueSize(peerId: PeerId): Int {
        synchronized(lock) {
            return queues[peerId]?.size ?: 0
        }
    }

    /**
     * Clears queues for all peers or a specific peer upon disconnection.
     */
    fun clearPeer(peerId: PeerId) {
        synchronized(lock) {
            queues.remove(peerId)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            queues.clear()
        }
    }

    private companion object {
        val EMPTY_KEY = ByteArrayKey(ByteArray(0))
    }
}

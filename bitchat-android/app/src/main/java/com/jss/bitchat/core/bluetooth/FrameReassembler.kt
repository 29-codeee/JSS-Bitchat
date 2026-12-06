package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.ByteArrayKey
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.mesh.asKey
import com.jss.bitchat.core.protocol.ProtocolLimits
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Result of feeding a BLE fragment into [FrameReassembler].
 */
sealed interface ReassemblyResult {
    data class Incomplete(
        val receivedFragments: Int,
        val totalFragments: Int
    ) : ReassemblyResult

    data class Complete(
        val frame: ByteArray
    ) : ReassemblyResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as Complete
            return frame.contentEquals(other.frame)
        }

        override fun hashCode(): Int = frame.contentHashCode()
    }

    data class DuplicateFragment(
        val fragmentIndex: Int
    ) : ReassemblyResult

    data class Rejected(
        val reason: String
    ) : ReassemblyResult
}

/**
 * Thread-safe, bounded per-peer reassembler for fragmented BLE GATT frames.
 *
 * Validates all header metadata before allocating reassembly buffers, limits
 * concurrent transfers per peer, and expires incomplete transfers after timeout.
 */
class FrameReassembler(
    private val maxLogicalFrameBytes: Int = ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES,
    private val maxConcurrentTransfersPerPeer: Int = BleFramingConstants.MAX_CONCURRENT_TRANSFERS_PER_PEER,
    private val reassemblyTimeoutMs: Long = BleFramingConstants.REASSEMBLY_TIMEOUT_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()

    private class PendingTransfer(
        val fragmentCount: Int,
        val totalLength: Int,
        val createdAtMs: Long,
        val fragments: MutableMap<Int, ByteArray> = HashMap(),
        var receivedPayloadBytes: Int = 0
    )

    private val activeByPeer = HashMap<PeerId, MutableMap<ByteArrayKey, PendingTransfer>>()
    private val recentlyCompletedByPeer = HashMap<PeerId, MutableMap<ByteArrayKey, Long>>()

    private fun createBoundedRecentMap(): MutableMap<ByteArrayKey, Long> {
        val cap = 64
        return object : LinkedHashMap<ByteArrayKey, Long>(cap, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ByteArrayKey, Long>?): Boolean {
                return size > cap
            }
        }
    }

    /**
     * Processes one incoming GATT fragment from [peerId].
     */
    fun onFragmentReceived(peerId: PeerId, rawFragment: ByteArray): ReassemblyResult {
        if (rawFragment.size <= BleFramingConstants.HEADER_SIZE_BYTES) {
            return ReassemblyResult.Rejected(
                "Fragment too short: ${rawFragment.size} bytes (must exceed ${BleFramingConstants.HEADER_SIZE_BYTES})"
            )
        }

        val buffer = ByteBuffer.wrap(rawFragment).order(ByteOrder.BIG_ENDIAN)

        val version = buffer.get()
        if (version != BleFramingConstants.FRAMING_VERSION) {
            return ReassemblyResult.Rejected("Unsupported framing version: $version")
        }

        val transferIdBytes = ByteArray(BleFramingConstants.TRANSFER_ID_SIZE_BYTES)
        buffer.get(transferIdBytes)
        val transferKey = transferIdBytes.asKey()

        val fragmentIndex = buffer.getShort().toInt() and 0xFFFF
        val fragmentCount = buffer.getShort().toInt() and 0xFFFF
        val totalLengthLong = buffer.getInt().toLong() and 0xFFFF_FFFFL

        if (totalLengthLong <= 0L || totalLengthLong > maxLogicalFrameBytes.toLong()) {
            return ReassemblyResult.Rejected(
                "Invalid declared total length $totalLengthLong (allowed 1..$maxLogicalFrameBytes)"
            )
        }
        val totalLength = totalLengthLong.toInt()

        if (fragmentCount <= 0 || fragmentCount > totalLength) {
            return ReassemblyResult.Rejected(
                "Invalid fragment count $fragmentCount for total length $totalLength"
            )
        }

        if (fragmentIndex < 0 || fragmentIndex >= fragmentCount) {
            return ReassemblyResult.Rejected(
                "Fragment index $fragmentIndex out of bounds [0, ${fragmentCount - 1}]"
            )
        }

        val chunkPayloadSize = buffer.remaining()
        if (chunkPayloadSize <= 0 || chunkPayloadSize > totalLength) {
            return ReassemblyResult.Rejected(
                "Invalid fragment payload size $chunkPayloadSize for total length $totalLength"
            )
        }

        val chunkPayload = ByteArray(chunkPayloadSize)
        buffer.get(chunkPayload)

        synchronized(lock) {
            val now = timeProvider()
            purgeExpiredLocked(now)

            val recentCompleted = recentlyCompletedByPeer[peerId]
            if (recentCompleted != null && recentCompleted.containsKey(transferKey)) {
                return ReassemblyResult.DuplicateFragment(fragmentIndex)
            }

            val peerTransfers = activeByPeer.getOrPut(peerId) { LinkedHashMap() }
            var transfer = peerTransfers[transferKey]

            if (transfer == null) {
                if (peerTransfers.size >= maxConcurrentTransfersPerPeer) {
                    return ReassemblyResult.Rejected(
                        "Concurrent transfer limit ($maxConcurrentTransfersPerPeer) reached for peer $peerId"
                    )
                }
                transfer = PendingTransfer(
                    fragmentCount = fragmentCount,
                    totalLength = totalLength,
                    createdAtMs = now
                )
                peerTransfers[transferKey] = transfer
            } else {
                if (transfer.fragmentCount != fragmentCount || transfer.totalLength != totalLength) {
                    return ReassemblyResult.Rejected(
                        "Inconsistent fragment metadata for transfer $transferKey"
                    )
                }
                if (transfer.fragments.containsKey(fragmentIndex)) {
                    return ReassemblyResult.DuplicateFragment(fragmentIndex)
                }
            }

            if (transfer.receivedPayloadBytes + chunkPayload.size > transfer.totalLength) {
                removeActiveTransferLocked(peerId, transferKey)
                return ReassemblyResult.Rejected(
                    "Accumulated fragment bytes exceed declared total length ${transfer.totalLength}"
                )
            }

            transfer.fragments[fragmentIndex] = chunkPayload
            transfer.receivedPayloadBytes += chunkPayload.size

            if (transfer.fragments.size < transfer.fragmentCount) {
                return ReassemblyResult.Incomplete(
                    receivedFragments = transfer.fragments.size,
                    totalFragments = transfer.fragmentCount
                )
            }

            if (transfer.receivedPayloadBytes != transfer.totalLength) {
                removeActiveTransferLocked(peerId, transferKey)
                return ReassemblyResult.Rejected(
                    "Reassembled byte count ${transfer.receivedPayloadBytes} != declared ${transfer.totalLength}"
                )
            }

            val assembled = ByteArray(transfer.totalLength)
            var destOffset = 0
            for (i in 0 until transfer.fragmentCount) {
                val part = transfer.fragments[i]
                if (part == null) {
                    removeActiveTransferLocked(peerId, transferKey)
                    return ReassemblyResult.Rejected("Missing fragment index $i during assembly")
                }
                System.arraycopy(part, 0, assembled, destOffset, part.size)
                destOffset += part.size
            }

            removeActiveTransferLocked(peerId, transferKey)
            recentlyCompletedByPeer.getOrPut(peerId) { createBoundedRecentMap() }[transferKey] = now

            return ReassemblyResult.Complete(assembled)
        }
    }

    private fun removeActiveTransferLocked(peerId: PeerId, transferKey: ByteArrayKey) {
        val peerTransfers = activeByPeer[peerId] ?: return
        peerTransfers.remove(transferKey)
        if (peerTransfers.isEmpty()) {
            activeByPeer.remove(peerId)
        }
    }

    /** Clears all incomplete and recent reassembly state for [peerId], e.g. on disconnect. */
    fun clearPeer(peerId: PeerId) {
        synchronized(lock) {
            activeByPeer.remove(peerId)
            recentlyCompletedByPeer.remove(peerId)
        }
    }

    /** Removes expired incomplete transfers across all peers and returns the count purged. */
    fun purgeExpired(): Int {
        synchronized(lock) {
            return purgeExpiredLocked(timeProvider())
        }
    }

    /** Returns count of active incomplete transfers currently tracked for [peerId]. */
    fun activeTransferCount(peerId: PeerId): Int {
        synchronized(lock) {
            purgeExpiredLocked(timeProvider())
            return activeByPeer[peerId]?.size ?: 0
        }
    }

    private fun purgeExpiredLocked(now: Long): Int {
        var purgedCount = 0

        val peerIterator = activeByPeer.entries.iterator()
        while (peerIterator.hasNext()) {
            val (_, transfers) = peerIterator.next()
            val transferIterator = transfers.entries.iterator()
            while (transferIterator.hasNext()) {
                val (_, transfer) = transferIterator.next()
                if (now - transfer.createdAtMs > reassemblyTimeoutMs) {
                    transferIterator.remove()
                    purgedCount++
                }
            }
            if (transfers.isEmpty()) {
                peerIterator.remove()
            }
        }

        val recentIterator = recentlyCompletedByPeer.entries.iterator()
        while (recentIterator.hasNext()) {
            val (_, completedMap) = recentIterator.next()
            val entryIterator = completedMap.entries.iterator()
            while (entryIterator.hasNext()) {
                val (_, completedAt) = entryIterator.next()
                if (now - completedAt > reassemblyTimeoutMs) {
                    entryIterator.remove()
                }
            }
            if (completedMap.isEmpty()) {
                recentIterator.remove()
            }
        }

        return purgedCount
    }
}

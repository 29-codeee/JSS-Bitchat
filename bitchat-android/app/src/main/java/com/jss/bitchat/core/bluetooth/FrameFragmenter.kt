package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.protocol.ProtocolLimits
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * Constants and header layout for BLE GATT framing.
 *
 * Wire header layout (17 bytes, big-endian):
 * - Offset 0     (1 byte): Framing version (1)
 * - Offset 1..8  (8 bytes): Transfer ID (unique per transfer, distinct from MeshPacket.packetId)
 * - Offset 9..10 (2 bytes): Fragment index (unsigned 16-bit, 0-based)
 * - Offset 11..12(2 bytes): Fragment count (unsigned 16-bit, >= 1)
 * - Offset 13..16(4 bytes): Total logical packet length (unsigned 32-bit, <= 4096)
 * - Offset 17..  (N bytes): Fragment payload (>= 1 byte)
 */
object BleFramingConstants {
    const val FRAMING_VERSION: Byte = 1
    const val TRANSFER_ID_SIZE_BYTES: Int = 8
    const val HEADER_SIZE_BYTES: Int = 1 + TRANSFER_ID_SIZE_BYTES + 2 + 2 + 4 // 17 bytes

    /** Default BLE ATT payload size (ATT MTU 23 - 3 bytes ATT overhead). */
    const val MIN_USABLE_ATT_PAYLOAD_BYTES: Int = 20

    const val MAX_CONCURRENT_TRANSFERS_PER_PEER: Int = 4
    const val REASSEMBLY_TIMEOUT_MS: Long = 30_000L
}

/**
 * Splits a complete logical frame (encoded MeshPacket or control message) into
 * MTU-bounded BLE GATT fragments.
 */
class FrameFragmenter(
    private val maxLogicalFrameBytes: Int = ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES,
    private val random: SecureRandom = SecureRandom()
) {
    /**
     * Fragments [logicalFrame] so every returned chunk is at most [usableAttPayloadBytes] bytes.
     *
     * @throws IllegalArgumentException if [logicalFrame] is empty or exceeds [maxLogicalFrameBytes],
     * or if [usableAttPayloadBytes] cannot accommodate the 17-byte header plus at least 1 payload byte.
     */
    fun fragment(
        logicalFrame: ByteArray,
        usableAttPayloadBytes: Int = BleFramingConstants.MIN_USABLE_ATT_PAYLOAD_BYTES,
        transferId: ByteArray = generateTransferId()
    ): List<ByteArray> {
        require(logicalFrame.isNotEmpty()) {
            "Logical frame must not be empty"
        }
        require(logicalFrame.size <= maxLogicalFrameBytes) {
            "Logical frame size ${logicalFrame.size} exceeds max $maxLogicalFrameBytes bytes"
        }
        require(transferId.size == BleFramingConstants.TRANSFER_ID_SIZE_BYTES) {
            "Transfer ID must be ${BleFramingConstants.TRANSFER_ID_SIZE_BYTES} bytes, was ${transferId.size}"
        }

        val maxChunkPayload = usableAttPayloadBytes - BleFramingConstants.HEADER_SIZE_BYTES
        require(maxChunkPayload >= 1) {
            "Usable ATT payload ($usableAttPayloadBytes) must exceed header size (${BleFramingConstants.HEADER_SIZE_BYTES})"
        }

        val fragmentCount = (logicalFrame.size + maxChunkPayload - 1) / maxChunkPayload
        require(fragmentCount in 1..0xFFFF) {
            "Fragment count $fragmentCount out of unsigned 16-bit bounds"
        }

        val fragments = ArrayList<ByteArray>(fragmentCount)
        var offset = 0
        for (index in 0 until fragmentCount) {
            val remaining = logicalFrame.size - offset
            val chunkSize = minOf(maxChunkPayload, remaining)

            val buffer = ByteBuffer.allocate(BleFramingConstants.HEADER_SIZE_BYTES + chunkSize)
                .order(ByteOrder.BIG_ENDIAN)

            buffer.put(BleFramingConstants.FRAMING_VERSION)
            buffer.put(transferId)
            buffer.putShort((index and 0xFFFF).toShort())
            buffer.putShort((fragmentCount and 0xFFFF).toShort())
            buffer.putInt(logicalFrame.size)
            buffer.put(logicalFrame, offset, chunkSize)

            fragments.add(buffer.array())
            offset += chunkSize
        }

        return fragments
    }

    fun generateTransferId(): ByteArray {
        val bytes = ByteArray(BleFramingConstants.TRANSFER_ID_SIZE_BYTES)
        random.nextBytes(bytes)
        return bytes
    }
}

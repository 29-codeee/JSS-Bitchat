package com.jss.bitchat.core.bluetooth

import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.PacketType
import com.jss.bitchat.core.protocol.ProtocolLimits
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Capability flags advertised in [BleHandshake].
 */
object BleHandshakeCapabilities {
    const val CAPABILITY_NONE: Int = 0x0000
    const val CAPABILITY_CAN_RELAY: Int = 0x0001

    const val PACKET_TYPE_DATA_MASK: Int = 0x01
    const val PACKET_TYPE_ACK_MASK: Int = 0x02
    const val PACKET_TYPE_CONTROL_MASK: Int = 0x04
    const val PACKET_TYPES_ALL_V1: Int =
        PACKET_TYPE_DATA_MASK or PACKET_TYPE_ACK_MASK or PACKET_TYPE_CONTROL_MASK
}

/**
 * Handshake payload exchanged over the BLE CONTROL characteristic before a link becomes READY.
 *
 * Binary wire format (27 bytes, big-endian):
 * - Offset 0..1  (2 bytes): Magic 'J', 'H' (0x4A, 0x48)
 * - Offset 2     (1 byte):  Protocol version (1)
 * - Offset 3     (1 byte):  Framing version (1)
 * - Offset 4     (1 byte):  Supported packet types bitmask
 * - Offset 5..6  (2 bytes): Capability flags (unsigned 16-bit)
 * - Offset 7..10 (4 bytes): Max accepted logical packet size (unsigned 32-bit)
 * - Offset 11..26(16 bytes): Originating PeerId raw 16-byte identity
 */
data class BleHandshake(
    val protocolVersion: Int = ProtocolLimits.PROTOCOL_VERSION,
    val framingVersion: Int = BleFramingConstants.FRAMING_VERSION.toInt() and 0xFF,
    val supportedPacketTypesMask: Int = BleHandshakeCapabilities.PACKET_TYPES_ALL_V1,
    val capabilityFlags: Int = BleHandshakeCapabilities.CAPABILITY_CAN_RELAY,
    val maxLogicalPacketSize: Int = ProtocolLimits.DEFAULT_MAX_PACKET_SIZE_BYTES,
    val peerId: PeerId
) {
    fun supportsPacketType(type: PacketType): Boolean {
        val bit = when (type) {
            PacketType.DATA -> BleHandshakeCapabilities.PACKET_TYPE_DATA_MASK
            PacketType.ACK -> BleHandshakeCapabilities.PACKET_TYPE_ACK_MASK
            PacketType.CONTROL -> BleHandshakeCapabilities.PACKET_TYPE_CONTROL_MASK
        }
        return (supportedPacketTypesMask and bit) != 0
    }

    fun toByteArray(): ByteArray {
        val buffer = ByteBuffer.allocate(WIRE_SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC_BYTES)
        buffer.put((protocolVersion and 0xFF).toByte())
        buffer.put((framingVersion and 0xFF).toByte())
        buffer.put((supportedPacketTypesMask and 0xFF).toByte())
        buffer.putShort((capabilityFlags and 0xFFFF).toShort())
        buffer.putInt(maxLogicalPacketSize)
        buffer.put(peerId.toByteArray())
        return buffer.array()
    }

    companion object {
        val MAGIC_BYTES = byteArrayOf(0x4A.toByte(), 0x48.toByte()) // "JH"
        const val WIRE_SIZE_BYTES: Int = 27

        fun fromByteArray(bytes: ByteArray): BleHandshake? {
            if (bytes.size != WIRE_SIZE_BYTES) return null
            if (bytes[0] != MAGIC_BYTES[0] || bytes[1] != MAGIC_BYTES[1]) return null

            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            buffer.position(2)

            val protocolVersion = buffer.get().toInt() and 0xFF
            val framingVersion = buffer.get().toInt() and 0xFF
            val packetTypesMask = buffer.get().toInt() and 0xFF
            val capabilityFlags = buffer.getShort().toInt() and 0xFFFF
            val maxPacketSizeLong = buffer.getInt().toLong() and 0xFFFF_FFFFL

            if (maxPacketSizeLong > Int.MAX_VALUE.toLong()) return null

            val idBytes = ByteArray(ProtocolLimits.ID_SIZE_BYTES)
            buffer.get(idBytes)

            return BleHandshake(
                protocolVersion = protocolVersion,
                framingVersion = framingVersion,
                supportedPacketTypesMask = packetTypesMask,
                capabilityFlags = capabilityFlags,
                maxLogicalPacketSize = maxPacketSizeLong.toInt(),
                peerId = PeerId.fromByteArray(idBytes)
            )
        }
    }
}

/**
 * Outcome of validating a remote peer's [BleHandshake] against our local parameters.
 */
sealed interface HandshakeNegotiationResult {
    data class Compatible(
        val remotePeerId: PeerId,
        val negotiatedMaxPacketSize: Int,
        val remoteHandshake: BleHandshake
    ) : HandshakeNegotiationResult

    data class Incompatible(
        val reason: String
    ) : HandshakeNegotiationResult
}

object BleHandshakeNegotiator {
    /**
     * Validates compatibility between [local] and [remote] handshake messages.
     */
    fun negotiate(local: BleHandshake, remote: BleHandshake): HandshakeNegotiationResult {
        if (remote.protocolVersion != ProtocolLimits.PROTOCOL_VERSION) {
            return HandshakeNegotiationResult.Incompatible(
                "Unsupported remote protocol version: ${remote.protocolVersion}"
            )
        }
        val expectedFraming = BleFramingConstants.FRAMING_VERSION.toInt() and 0xFF
        if (remote.framingVersion != expectedFraming) {
            return HandshakeNegotiationResult.Incompatible(
                "Unsupported remote framing version: ${remote.framingVersion}"
            )
        }
        if (remote.peerId == local.peerId) {
            return HandshakeNegotiationResult.Incompatible(
                "Self-connection rejected (remote PeerId matches local PeerId)"
            )
        }
        if (remote.maxLogicalPacketSize < ProtocolLimits.HEADER_SIZE_BYTES) {
            return HandshakeNegotiationResult.Incompatible(
                "Remote maxLogicalPacketSize ${remote.maxLogicalPacketSize} smaller than minimum packet header (${ProtocolLimits.HEADER_SIZE_BYTES})"
            )
        }
        if (!remote.supportsPacketType(PacketType.DATA) || !remote.supportsPacketType(PacketType.ACK)) {
            return HandshakeNegotiationResult.Incompatible(
                "Remote peer does not support required DATA and ACK packet types"
            )
        }

        val effectiveMaxSize = minOf(local.maxLogicalPacketSize, remote.maxLogicalPacketSize)
        return HandshakeNegotiationResult.Compatible(
            remotePeerId = remote.peerId,
            negotiatedMaxPacketSize = effectiveMaxSize,
            remoteHandshake = remote
        )
    }
}

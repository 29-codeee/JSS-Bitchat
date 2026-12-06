package com.jss.bitchat.core.mesh

import com.jss.bitchat.core.protocol.ProtocolLimits
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/**
 * Canonical 16-byte identifier represented as a 32-character hexadecimal string.
 * Aligns with docs/networking/engine-guide/02-architecture.md.
 *
 * Hex input is normalized to lowercase at construction so that wire-decoded
 * identifiers and diagnostics that use uppercase hex always compare and hash
 * as the same peer.
 */
class PeerId(value: String) {
    val value: String = value.lowercase(Locale.ROOT)

    init {
        require(this.value.length == ProtocolLimits.ID_SIZE_BYTES * 2) {
            "PeerId value must be exactly ${ProtocolLimits.ID_SIZE_BYTES * 2} hex characters, was ${this.value.length}: $value"
        }
        require(this.value.all { it in '0'..'9' || it in 'a'..'f' }) {
            "PeerId must contain only valid hexadecimal characters: $value"
        }
    }

    /**
     * Converts this canonical hex PeerId into its raw 16-byte array representation.
     */
    fun toByteArray(): ByteArray {
        val bytes = ByteArray(ProtocolLimits.ID_SIZE_BYTES)
        for (i in 0 until ProtocolLimits.ID_SIZE_BYTES) {
            val high = Character.digit(value[i * 2], 16)
            val low = Character.digit(value[i * 2 + 1], 16)
            bytes[i] = ((high shl 4) or low).toByte()
        }
        return bytes
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PeerId) return false
        return value == other.value
    }

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value

    companion object {
        /**
         * Reserved all-zero destination that addresses every node in the mesh.
         *
         * The protocol explicitly reserves this value instead of inferring
         * broadcast from an otherwise invalid address. Real identities are
         * generated from a 128-bit random source, so the collision probability
         * is negligible; a node that somehow generated this value must be
         * rejected at identity creation.
         */
        val BROADCAST: PeerId = PeerId("00000000000000000000000000000000")

        /**
         * Creates a canonical lowercase hex [PeerId] from raw 16 bytes.
         */
        fun fromByteArray(bytes: ByteArray): PeerId {
            require(bytes.size == ProtocolLimits.ID_SIZE_BYTES) {
                "Byte array must be exactly ${ProtocolLimits.ID_SIZE_BYTES} bytes, was ${bytes.size}"
            }
            val hex = buildString(ProtocolLimits.ID_SIZE_BYTES * 2) {
                for (b in bytes) {
                    val intVal = b.toInt() and 0xFF
                    val hexStr = Integer.toHexString(intVal)
                    if (hexStr.length == 1) append('0')
                    append(hexStr)
                }
            }
            return PeerId(hex)
        }
    }
}

/**
 * Wrapper for ByteArray keys in HashMaps/HashSets that provides content-based equals and hashCode.
 */
class ByteArrayKey(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as ByteArrayKey
        return bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = bytes.joinToString("") { "%02x".format(it) }
}

fun ByteArray.asKey(): ByteArrayKey = ByteArrayKey(this)

/**
 * Raw incoming frame received over the transport link.
 */
data class ReceivedFrame(
    val from: PeerId,
    val bytes: ByteArray,
    val receivedAtEpochMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as ReceivedFrame
        if (from != other.from) return false
        if (!bytes.contentEquals(other.bytes)) return false
        if (receivedAtEpochMs != other.receivedAtEpochMs) return false
        return true
    }

    override fun hashCode(): Int {
        var result = from.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + receivedAtEpochMs.hashCode()
        return result
    }
}

/**
 * Link lifecycle events emitted by the transport layer.
 */
sealed interface LinkEvent {
    data class Connected(val peerId: PeerId) : LinkEvent
    data class Disconnected(val peerId: PeerId, val reason: String?) : LinkEvent
    data class Failed(val peerId: PeerId?, val reason: String) : LinkEvent
}

/**
 * Result of submitting a packet to the transport.
 */
sealed interface SendResult {
    data object Accepted : SendResult
    data class Rejected(val reason: String) : SendResult
}

/**
 * Low-level packet transport contract as defined in docs/networking/engine-guide/02-architecture.md.
 */
interface PacketTransport {
    val receivedFrames: Flow<ReceivedFrame>
    val linkEvents: Flow<LinkEvent>

    suspend fun send(peerId: PeerId, frame: ByteArray): SendResult
    fun connectedPeers(): Set<PeerId>
}


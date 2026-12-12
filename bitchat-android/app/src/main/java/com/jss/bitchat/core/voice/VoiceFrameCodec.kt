package com.jss.bitchat.core.voice

import com.jss.bitchat.core.protocol.ProtocolLimits
import com.jss.bitchat.core.security.MeshE2eeCrypto
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decoded E2E-encrypted real-time voice frame.
 */
data class DecodedVoiceFrame(
    val callIdHash: Int,
    val sequence: Int,
    val sampleCount: Int,
    val adpcmPayload: ByteArray
)

/**
 * Compact binary wire format for real-time end-to-end encrypted voice audio
 * over the Bluetooth LE mesh (zero JSON or Base64 bloat).
 *
 * Wire layout (22-byte header + AES-256-GCM ciphertext with 16-byte tag):
 * - Byte  0:      MAGIC = 0x56 ('V') — never collides with JSON '{' (0x7B)
 * - Byte  1:      VERSION = 0x01 (8 kHz mono IMA ADPCM)
 * - Bytes 2..5:   callIdHash (32-bit big-endian)
 * - Bytes 6..7:   sequenceNumber (16-bit big-endian unsigned)
 * - Bytes 8..9:   sampleCount (16-bit big-endian unsigned)
 * - Bytes 10..21: AES-256-GCM 12-byte IV
 * - Bytes 22..N:  AES-256-GCM ciphertext (encrypting IMA ADPCM block)
 *
 * Middle multi-hop relay phones only see opaque encrypted bytes and cannot
 * listen to or tamper with the call audio.
 */
object VoiceFrameCodec {

    const val MAGIC: Byte = 0x56 // 'V'
    const val VERSION: Byte = 0x01
    const val HEADER_SIZE_BYTES: Int = 22
    private const val IV_SIZE_BYTES: Int = 12

    fun isVoiceFrame(bytes: ByteArray): Boolean {
        return bytes.size > HEADER_SIZE_BYTES + 16 &&
            bytes[0] == MAGIC &&
            bytes[1] == VERSION
    }

    fun callIdHash(callId: String): Int = callId.hashCode()

    fun encodeEncrypted(
        callIdHash: Int,
        sequence: Int,
        sampleCount: Int,
        adpcmPayload: ByteArray,
        myPrivateKeyBase64: String,
        recipientPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String
    ): ByteArray {
        val aad = buildFrameAad(callIdHash, sequence, sampleCount)
        val (iv, ciphertext) = MeshE2eeCrypto.encryptRaw(
            myPrivateKeyBase64 = myPrivateKeyBase64,
            recipientPublicKeyBase64 = recipientPublicKeyBase64,
            senderPeerHex = senderPeerHex,
            recipientPeerHex = recipientPeerHex,
            plaintext = adpcmPayload,
            extraAad = aad
        )

        val totalSize = HEADER_SIZE_BYTES + ciphertext.size
        require(totalSize <= ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES) {
            "Voice frame ($totalSize bytes) exceeds BLE packet limit (${ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES})"
        }

        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.put(VERSION)
        buffer.putInt(callIdHash)
        buffer.putShort((sequence and 0xFFFF).toShort())
        buffer.putShort((sampleCount and 0xFFFF).toShort())
        buffer.put(iv)
        buffer.put(ciphertext)
        return buffer.array()
    }

    fun decodeAndDecrypt(
        wireBytes: ByteArray,
        myPrivateKeyBase64: String,
        senderPublicKeyBase64: String,
        senderPeerHex: String,
        recipientPeerHex: String
    ): DecodedVoiceFrame? {
        if (!isVoiceFrame(wireBytes)) return null

        val buffer = ByteBuffer.wrap(wireBytes).order(ByteOrder.BIG_ENDIAN)
        buffer.get() // magic
        buffer.get() // version
        val callIdHash = buffer.int
        val sequence = buffer.short.toInt() and 0xFFFF
        val sampleCount = buffer.short.toInt() and 0xFFFF
        val iv = ByteArray(IV_SIZE_BYTES)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val aad = buildFrameAad(callIdHash, sequence, sampleCount)
        val adpcm = MeshE2eeCrypto.decryptRaw(
            myPrivateKeyBase64 = myPrivateKeyBase64,
            senderPublicKeyBase64 = senderPublicKeyBase64,
            senderPeerHex = senderPeerHex,
            recipientPeerHex = recipientPeerHex,
            iv = iv,
            ciphertext = ciphertext,
            extraAad = aad
        )
        return DecodedVoiceFrame(
            callIdHash = callIdHash,
            sequence = sequence,
            sampleCount = sampleCount,
            adpcmPayload = adpcm
        )
    }

    private fun buildFrameAad(callIdHash: Int, sequence: Int, sampleCount: Int): ByteArray {
        return ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(callIdHash)
            .putShort((sequence and 0xFFFF).toShort())
            .putShort((sampleCount and 0xFFFF).toShort())
            .array()
    }
}

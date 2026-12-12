package com.jss.bitchat.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Application-layer payloads carried inside [MeshPacket.payload] over the
 * Bluetooth LE mesh.
 *
 * Every payload encodes to compact UTF-8 JSON within
 * [ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES] (4020 bytes). Larger files
 * are transmitted as a [FileOffer] followed by [FileChunk] packets.
 */
@Serializable
sealed interface MeshAppPayload {

    @Serializable
    @SerialName("profile")
    data class Profile(
        val peerHexId: String,
        val fullName: String,
        val initials: String,
        val avatarColor: String,
        val roleLabel: String,
        val campus: String,
        val publicKeyBase64: String? = null,
        val isReply: Boolean = false
    ) : MeshAppPayload

    /**
     * End-to-end encrypted envelope (ECDH P-256 + AES-256-GCM) wrapping any
     * private 1-to-1 [MeshAppPayload] so intermediate multi-hop relay nodes
     * cannot inspect or tamper with the plaintext.
     */
    @Serializable
    @SerialName("e2ee")
    data class EncryptedEnvelope(
        val senderPublicKeyBase64: String,
        val ivBase64: String,
        val ciphertextBase64: String
    ) : MeshAppPayload

    @Serializable
    @SerialName("chat")
    data class Chat(
        val conversationId: String,
        val isGroup: Boolean = false,
        val groupTitle: String? = null,
        val senderName: String,
        val senderInitials: String,
        val senderColor: String,
        val text: String,
        val attachmentName: String? = null,
        val attachmentBadge: String? = null,
        val attachmentSizeLabel: String? = null,
        val sentAtEpochMs: Long,
        val attachmentTransferId: String? = null,
        val attachmentMimeType: String? = null,
        val attachmentTotalChunks: Int = 0,
        val clientMessageId: String? = null
    ) : MeshAppPayload

    @Serializable
    data class GroupMemberPayload(
        val peerHexId: String,
        val fullName: String,
        val initials: String,
        val avatarColor: String
    )

    /**
     * End-to-end encrypted private group synchronization payload sent pairwise
     * to group members over the BLE mesh so intermediate relay phones cannot
     * read group metadata or membership.
     */
    @Serializable
    @SerialName("group_sync")
    data class GroupSync(
        val groupId: String,
        val title: String,
        val avatarColor: String = "avatar-study",
        val creatorPeerHexId: String,
        val members: List<GroupMemberPayload>,
        val updatedAtEpochMs: Long,
        val action: String = "create", // "create", "update", "rename", "leave"
        val actorName: String = ""
    ) : MeshAppPayload

    @Serializable
    @SerialName("announcement")
    data class Announcement(
        val remoteId: String,
        val tag: String,
        val title: String,
        val body: String,
        val authorName: String,
        val authorInitials: String,
        val authorColor: String,
        val createdAtEpochMs: Long
    ) : MeshAppPayload

    @Serializable
    @SerialName("note")
    data class SharedNote(
        val remoteId: String,
        val category: String,
        val title: String,
        val description: String,
        val noteType: String,
        val authorName: String,
        val authorInitials: String,
        val authorColor: String,
        val fileName: String? = null,
        val mimeType: String? = null,
        val sizeBytes: Long = 0L,
        val sizeLabel: String,
        val createdAtEpochMs: Long,
        val totalChunks: Int = 0
    ) : MeshAppPayload

    @Serializable
    @SerialName("file_offer")
    data class FileOffer(
        val transferId: String,
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val totalChunks: Int,
        val senderName: String,
        val senderInitials: String,
        val senderColor: String,
        val createdAtEpochMs: Long
    ) : MeshAppPayload

    @Serializable
    @SerialName("file_response")
    data class FileResponse(
        val transferId: String,
        val accepted: Boolean
    ) : MeshAppPayload

    @Serializable
    @SerialName("file_chunk")
    data class FileChunk(
        val transferId: String,
        val chunkIndex: Int,
        val totalChunks: Int,
        val dataBase64: String
    ) : MeshAppPayload

    /**
     * Requests missing (or all) chunks of a shared study note or broadcast file
     * transfer when BLE packets were dropped or the receiver reconnected mid-transfer.
     */
    @Serializable
    @SerialName("file_chunk_request")
    data class FileChunkRequest(
        val transferId: String,
        val missingIndices: List<Int> = emptyList()
    ) : MeshAppPayload

    /**
     * End-to-end encrypted call control signaling (offer, ringing, accept,
     * decline, end, busy) sent reliably over the BLE mesh.
     */
    @Serializable
    @SerialName("call_signal")
    data class CallSignal(
        val callId: String,
        val action: String, // "offer", "ringing", "accept", "decline", "end", "busy"
        val callerName: String,
        val callerInitials: String,
        val callerColor: String,
        val sentAtEpochMs: Long
    ) : MeshAppPayload
}

object MeshAppPayloadCodec {
    /**
     * Raw bytes per file chunk. 1536 raw bytes expands to 2048 Base64 bytes;
     * after wrapping in [MeshAppPayload.FileChunk] JSON (~2170 bytes), encrypting
     * with AES-256-GCM (+16 bytes), and Base64-encoding inside
     * [MeshAppPayload.EncryptedEnvelope], the full wire payload is ~3135 bytes —
     * safely below [ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES] (4020 bytes).
     */
    const val MAX_RAW_CHUNK_BYTES: Int = 1536

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun encode(payload: MeshAppPayload): ByteArray {
        val bytes = json.encodeToString<MeshAppPayload>(payload).toByteArray(Charsets.UTF_8)
        require(bytes.size <= ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES) {
            "Encoded MeshAppPayload (${bytes.size} bytes) exceeds protocol limit (${ProtocolLimits.DEFAULT_MAX_PAYLOAD_SIZE_BYTES})"
        }
        return bytes
    }

    /**
     * Decodes a structured [MeshAppPayload] from wire bytes, returning `null`
     * if the payload is legacy plain text or an unrecognized format.
     */
    fun decode(bytes: ByteArray): MeshAppPayload? {
        if (bytes.isEmpty()) return null
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (!text.startsWith("{")) return null
        return try {
            json.decodeFromString<MeshAppPayload>(text)
        } catch (_: Exception) {
            null
        }
    }
}

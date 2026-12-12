package com.jss.bitchat.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Local Room entities mirroring the relational schema in `database/schema.sql`
 * so the Android app works 100% offline in low-network campus regions.
 */

@Entity(
    tableName = "users",
    indices = [Index(value = ["peerHexId"], unique = true)]
)
data class PeerEntity(
    @PrimaryKey val id: String,
    val peerHexId: String? = null,
    val fullName: String,
    val initials: String,
    val avatarColor: String = "avatar-me",
    val roleLabel: String,
    val campus: String = "JSS Campus",
    val statusLabel: String = "Active now",
    val isSelf: Boolean = false,
    val isNearby: Boolean = false,
    val isBleConnected: Boolean = false,
    val signalBars: Int = 4,
    val publicKeyBase64: String? = null,
    val lastSeenAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val peerHexId: String? = null,
    val title: String,
    val initials: String,
    val avatarColor: String,
    val roleLabel: String,
    val statusLabel: String = "Active now",
    val isGroup: Boolean = false,
    val memberCount: Int = 2,
    val unread: Boolean = false,
    val lastMessagePreview: String = "",
    val displayTime: String = "Just now",
    val relaySummary: String = "Direct BLE mesh link",
    val relayHopsJson: String = "[]",
    val memberListJson: String = "[]",
    val lastActivityAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["conversationId", "createdAt"]),
        Index(value = ["packetId"])
    ]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val packetId: String? = null,
    val conversationId: String,
    val senderId: String? = null,
    val senderName: String? = null,
    val entryType: String = "message", // "message", "relay_notice", "day_divider"
    val body: String? = null,
    val dayLabel: String? = null,
    val relayLabel: String? = null,
    val hasAttachment: Boolean = false,
    val attachmentName: String? = null,
    val attachmentBadge: String? = null,
    val attachmentSizeLabel: String? = null,
    val attachmentLocalPath: String? = null,
    val deliveryStatus: String = "delivered", // "queued", "relayed", "delivered", "read", "failed"
    val displayTime: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "announcements",
    indices = [Index(value = ["remoteId"], unique = true)]
)
data class AnnouncementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val remoteId: String,
    val tag: String, // "Campus update", "Academic", "Community"
    val title: String,
    val body: String,
    val authorId: String? = null,
    val authorName: String,
    val authorInitials: String,
    val authorColor: String = "avatar-me",
    val featured: Boolean = false,
    val displayDate: String = "Just now",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "shared_notes",
    indices = [Index(value = ["remoteId"], unique = true)]
)
data class SharedNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val remoteId: String,
    val category: String, // "Computer Science", "Biology", "Mathematics"
    val title: String,
    val description: String,
    val noteType: String = "Shared note",
    val authorId: String? = null,
    val authorName: String,
    val authorInitials: String,
    val authorColor: String = "avatar-me",
    val fileName: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long = 0L,
    val sizeLabel: String = "0 B",
    val localFilePath: String? = null,
    val availableOffline: Boolean = true,
    val displayDate: String = "Just now",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "file_transfers")
data class FileTransferEntity(
    @PrimaryKey val id: String,
    val direction: String, // "incoming", "outgoing"
    val peerId: String,
    val peerHexId: String? = null,
    val peerName: String,
    val peerInitials: String,
    val peerColor: String,
    val filesJson: String,
    val status: String, // "waiting", "sending", "sent", "received", "declined"
    val progress: Int = 0,
    val localFilePath: String? = null,
    val displayTime: String = "Just now",
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class TransferFileItem(
    val name: String,
    val sizeBytes: Long,
    val mimeType: String = "application/octet-stream"
)

@Serializable
data class RelayHopItem(
    val name: String,
    val initials: String,
    val isRelay: Boolean = false
)

@Serializable
data class GroupMemberItem(
    val peerHexId: String,
    val fullName: String,
    val initials: String,
    val avatarColor: String = "avatar-maya"
)

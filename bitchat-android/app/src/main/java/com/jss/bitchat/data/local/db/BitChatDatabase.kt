package com.jss.bitchat.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Database(
    entities = [
        PeerEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        AnnouncementEntity::class,
        SharedNoteEntity::class,
        FileTransferEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class BitChatDatabase : RoomDatabase() {
    abstract fun bitChatDao(): BitChatDao
}

/**
 * Initializes only the real campus broadcast room on first launch —
 * zero dummy users, zero fake messages, zero fake announcements or files.
 */
object BitChatInitialData {
    const val CAMPUS_BROADCAST_ID = "campus-broadcast"
    private val json = Json { encodeDefaults = true }

    suspend fun ensureCampusBroadcastChannel(dao: BitChatDao) {
        if (dao.getConversationById(CAMPUS_BROADCAST_ID) != null) return
        dao.upsertConversation(
            ConversationEntity(
                id = CAMPUS_BROADCAST_ID,
                peerHexId = null,
                title = "JSS Campus Broadcast",
                initials = "JB",
                avatarColor = "avatar-study",
                roleLabel = "All nearby BLE mesh devices",
                statusLabel = "Multi-hop broadcast channel",
                isGroup = true,
                memberCount = 1,
                unread = false,
                lastMessagePreview = "Start BLE Mesh to chat with nearby devices",
                displayTime = "",
                relaySummary = "Broadcasts flood across nearby Bluetooth LE peers",
                relayHopsJson = json.encodeToString(
                    listOf(
                        RelayHopItem("You", "ME", isRelay = false),
                        RelayHopItem("Nearby BLE Peers", "BLE", isRelay = true)
                    )
                ),
                lastActivityAt = System.currentTimeMillis()
            )
        )
    }
}

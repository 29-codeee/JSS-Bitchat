package com.jss.bitchat.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BitChatDao {

    // -------------------------------------------------------------------------
    // Users / Mesh Peers
    // -------------------------------------------------------------------------

    @Query("SELECT COUNT(*) FROM users")
    suspend fun countUsers(): Int

    @Query("SELECT * FROM users WHERE isSelf = 1 LIMIT 1")
    fun observeSelfUser(): Flow<PeerEntity?>

    @Query("SELECT * FROM users WHERE isSelf = 1 LIMIT 1")
    suspend fun getSelfUser(): PeerEntity?

    @Query("SELECT * FROM users WHERE isSelf = 0 ORDER BY isBleConnected DESC, isNearby DESC, signalBars DESC, fullName ASC")
    fun observePeers(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM users WHERE id = :id LIMIT 1")
    suspend fun getPeerById(id: String): PeerEntity?

    @Query("SELECT * FROM users WHERE peerHexId = :peerHexId LIMIT 1")
    suspend fun getPeerByHexId(peerHexId: String): PeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: PeerEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPeers(peers: List<PeerEntity>)

    @Query(
        """
        UPDATE users
        SET isBleConnected = :connected,
            isNearby = :nearby,
            statusLabel = :statusLabel,
            signalBars = :signalBars,
            lastSeenAt = :lastSeenAt
        WHERE peerHexId = :peerHexId
        """
    )
    suspend fun updatePeerConnectivity(
        peerHexId: String,
        connected: Boolean,
        nearby: Boolean,
        statusLabel: String,
        signalBars: Int,
        lastSeenAt: Long
    )

    @Query("UPDATE users SET isBleConnected = 0 WHERE isSelf = 0")
    suspend fun clearAllBleConnectedFlags()

    // -------------------------------------------------------------------------
    // Conversations
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM conversations ORDER BY lastActivityAt DESC, id ASC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getConversationById(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE peerHexId = :peerHexId LIMIT 1")
    suspend fun getConversationByPeerHexId(peerHexId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversations(conversations: List<ConversationEntity>)

    @Query("SELECT * FROM conversations WHERE isGroup = 1 AND id != 'campus-broadcast' ORDER BY lastActivityAt DESC")
    suspend fun getCustomGroups(): List<ConversationEntity>

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query("UPDATE conversations SET unread = 0 WHERE id = :conversationId")
    suspend fun markConversationRead(conversationId: String)

    @Query(
        """
        UPDATE conversations
        SET lastMessagePreview = :preview,
            displayTime = :displayTime,
            lastActivityAt = :lastActivityAt,
            unread = :unread
        WHERE id = :conversationId
        """
    )
    suspend fun updateConversationPreview(
        conversationId: String,
        preview: String,
        displayTime: String,
        lastActivityAt: Long,
        unread: Boolean
    )

    // -------------------------------------------------------------------------
    // Messages
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC, id ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC, id ASC")
    suspend fun getMessagesForConversation(conversationId: String): List<MessageEntity>

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun deleteMessageById(id: Long)

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun getMessageById(id: Long): MessageEntity?

    @Query("SELECT * FROM messages WHERE packetId = :packetId LIMIT 1")
    suspend fun getMessageByPacketId(packetId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Query("UPDATE messages SET deliveryStatus = :status WHERE packetId = :packetId")
    suspend fun updateMessageDeliveryStatus(packetId: String, status: String)

    @Query("UPDATE messages SET deliveryStatus = :status WHERE id = :id")
    suspend fun updateMessageDeliveryStatusById(id: Long, status: String)

    @Query("UPDATE messages SET packetId = :newPacketId, deliveryStatus = :status WHERE id = :id")
    suspend fun updateMessagePacketAndStatus(id: Long, newPacketId: String, status: String)

    @Query(
        """
        UPDATE messages
        SET attachmentLocalPath = :localPath,
            attachmentSizeLabel = :sizeLabel
        WHERE id = :messageId
        """
    )
    suspend fun updateMessageAttachment(messageId: Long, localPath: String, sizeLabel: String)

    @Query(
        """
        SELECT * FROM messages
        WHERE conversationId = :conversationId
          AND senderId = 'me'
          AND deliveryStatus IN ('queued', 'failed')
          AND entryType = 'message'
        ORDER BY createdAt ASC, id ASC
        """
    )
    suspend fun getQueuedOutgoingMessages(conversationId: String): List<MessageEntity>

    // -------------------------------------------------------------------------
    // Announcements
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM announcements ORDER BY featured DESC, createdAt DESC, id DESC")
    fun observeAnnouncements(): Flow<List<AnnouncementEntity>>

    @Query("SELECT * FROM announcements WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getAnnouncementByRemoteId(remoteId: String): AnnouncementEntity?

    @Query("SELECT * FROM announcements ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentAnnouncements(limit: Int = 20): List<AnnouncementEntity>

    @Query("SELECT * FROM announcements WHERE id = :id LIMIT 1")
    suspend fun getAnnouncementById(id: Long): AnnouncementEntity?

    @Query("DELETE FROM announcements WHERE id = :id")
    suspend fun deleteAnnouncementById(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAnnouncement(announcement: AnnouncementEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAnnouncements(announcements: List<AnnouncementEntity>)

    // -------------------------------------------------------------------------
    // Shared Study Notes
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM shared_notes ORDER BY createdAt DESC, id DESC")
    fun observeNotes(): Flow<List<SharedNoteEntity>>

    @Query("SELECT * FROM shared_notes WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getNoteByRemoteId(remoteId: String): SharedNoteEntity?

    @Query("SELECT * FROM shared_notes ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentNotes(limit: Int = 10): List<SharedNoteEntity>

    @Query("SELECT * FROM shared_notes WHERE availableOffline = 0 AND fileName IS NOT NULL ORDER BY createdAt DESC LIMIT 10")
    suspend fun getIncompleteNotes(): List<SharedNoteEntity>

    @Query(
        """
        UPDATE shared_notes
        SET localFilePath = :localFilePath,
            availableOffline = :availableOffline
        WHERE remoteId = :remoteId
        """
    )
    suspend fun updateNoteLocalFile(remoteId: String, localFilePath: String, availableOffline: Boolean)

    @Query("SELECT * FROM shared_notes WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: Long): SharedNoteEntity?

    @Query("DELETE FROM shared_notes WHERE id = :id")
    suspend fun deleteNoteById(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNote(note: SharedNoteEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNotes(notes: List<SharedNoteEntity>)

    // -------------------------------------------------------------------------
    // File Transfers
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM file_transfers ORDER BY createdAt DESC, id DESC")
    fun observeTransfers(): Flow<List<FileTransferEntity>>

    @Query("SELECT * FROM file_transfers WHERE id = :id LIMIT 1")
    suspend fun getTransferById(id: String): FileTransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransfer(transfer: FileTransferEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransfers(transfers: List<FileTransferEntity>)

    @Query(
        """
        UPDATE file_transfers
        SET status = :status,
            progress = :progress,
            displayTime = :displayTime,
            localFilePath = COALESCE(:localFilePath, localFilePath)
        WHERE id = :transferId
        """
    )
    suspend fun updateTransferStatus(
        transferId: String,
        status: String,
        progress: Int,
        displayTime: String,
        localFilePath: String? = null
    )

    @Query("DELETE FROM file_transfers WHERE id = :transferId")
    suspend fun deleteTransferById(transferId: String)

    @Query("DELETE FROM file_transfers WHERE status NOT IN ('waiting', 'sending')")
    suspend fun clearCompletedTransfers()
}

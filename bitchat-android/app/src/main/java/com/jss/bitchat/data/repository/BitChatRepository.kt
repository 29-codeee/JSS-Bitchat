package com.jss.bitchat.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import com.jss.bitchat.core.protocol.MeshAppPayloadCodec
import com.jss.bitchat.core.protocol.ProtocolLimits
import com.jss.bitchat.core.security.LocalKeyPairStore
import com.jss.bitchat.core.security.MeshE2eeCrypto
import com.jss.bitchat.core.voice.ActiveAudioCredentials
import com.jss.bitchat.core.voice.BleVoiceCallManager
import com.jss.bitchat.core.voice.VoiceCallState
import com.jss.bitchat.core.voice.VoiceFrameCodec
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.data.local.db.BitChatDao
import com.jss.bitchat.data.local.db.BitChatInitialData
import com.jss.bitchat.data.local.db.ConversationEntity
import com.jss.bitchat.data.local.db.FileTransferEntity
import com.jss.bitchat.data.local.db.GroupMemberItem
import com.jss.bitchat.data.local.db.MessageEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.RelayHopItem
import com.jss.bitchat.data.local.db.SharedNoteEntity
import com.jss.bitchat.data.local.db.TransferFileItem
import com.jss.bitchat.service.BitChatNotificationHelper
import com.jss.bitchat.service.MeshSessionController
import com.jss.bitchat.service.MeshSessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

data class MeshActivityItem(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String,
    val title: String,
    val detail: String
)

data class PickedLocalFile(
    val uri: Uri? = null,
    val name: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val rawBytes: ByteArray? = null
)

sealed interface ActionResult {
    data class Success(val message: String) : ActionResult
    data class Error(val message: String) : ActionResult
}

/**
 * Real offline-first repository bridging:
 * 1. Bluetooth LE Mesh networking ([MeshSessionController])
 * 2. On-device Room SQLite persistence ([BitChatDao])
 * 3. Device local file storage & Android FileProvider
 *
 * Contains zero hardcoded dummy users, messages, announcements, notes, or transfers.
 * Supports store-and-forward: messages queued while offline automatically flush
 * when the destination BLE peer connects.
 */
@Singleton
class BitChatRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: BitChatDao,
    private val session: MeshSessionController,
    private val keyPairStore: LocalKeyPairStore,
    private val voiceCallManager: BleVoiceCallManager,
    private val notificationHelper: BitChatNotificationHelper
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var activeViewingConversationId: String? = null

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _meshActivity = MutableStateFlow<List<MeshActivityItem>>(emptyList())
    val meshActivity: StateFlow<List<MeshActivityItem>> = _meshActivity.asStateFlow()

    private val _incomingNoteProgress = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    val incomingNoteProgress: StateFlow<Map<String, Pair<Int, Int>>> = _incomingNoteProgress.asStateFlow()

    fun setActiveViewingConversation(conversationId: String?) {
        activeViewingConversationId = conversationId
    }

    private sealed interface E2eeWrapResult {
        data class Encrypted(val wireBytes: ByteArray) : E2eeWrapResult
        data object MissingRecipientKey : E2eeWrapResult
        data class Failed(val reason: String) : E2eeWrapResult
    }

    private sealed interface IncomingChunkTarget {
        data class FileTransfer(val transferId: String) : IncomingChunkTarget
        data class ChatAttachment(val messageId: Long, val sizeBytes: Long) : IncomingChunkTarget
        data class SharedNoteFile(val remoteId: String) : IncomingChunkTarget
    }

    private data class OutgoingPendingFile(
        val destination: PeerId,
        val fileName: String,
        val bytes: ByteArray
    )

    private class IncomingChunkBuffer(
        @Volatile var fileName: String? = null,
        @Volatile var totalChunks: Int = 0,
        @Volatile var target: IncomingChunkTarget? = null,
        @Volatile var lastChunkAtMs: Long = System.currentTimeMillis(),
        val chunks: ConcurrentHashMap<Int, ByteArray> = ConcurrentHashMap(),
        val finalized: AtomicBoolean = AtomicBoolean(false)
    )

    private val outgoingFiles = ConcurrentHashMap<String, OutgoingPendingFile>()
    private val incomingBuffers = ConcurrentHashMap<String, IncomingChunkBuffer>()
    private val noteSenderByRemoteId = ConcurrentHashMap<String, String>()
    private val noteRecoveryJobs = ConcurrentHashMap<String, Job>()
    private val lastChunkServeAt = ConcurrentHashMap<String, Long>()
    private val deletedRemoteIds = ConcurrentHashMap.newKeySet<String>()
    private val earlyAcks = ConcurrentHashMap.newKeySet<String>()
    private val groupPacketToMessageId = ConcurrentHashMap<String, Long>()
    private val lastProfileReplyAt = ConcurrentHashMap<String, Long>()
    private val syncedRemoteIdsByPeer = ConcurrentHashMap<String, MutableSet<String>>()

    val meshSessionState: StateFlow<MeshSessionState> = session.state
    val voiceCallState: StateFlow<VoiceCallState> = voiceCallManager.callState
    val selfProfile: Flow<PeerEntity?> = dao.observeSelfUser()
    val peers: Flow<List<PeerEntity>> = dao.observePeers()
    val conversations: Flow<List<ConversationEntity>> = dao.observeConversations()
    val announcements: Flow<List<AnnouncementEntity>> = dao.observeAnnouncements()
    val notes: Flow<List<SharedNoteEntity>> = dao.observeNotes()
    val transfers: Flow<List<FileTransferEntity>> = dao.observeTransfers()

    init {
        voiceCallManager.bindTransport(
            sendVoiceFrame = { destination, wireBytes ->
                session.sendControl(destination, wireBytes)
            },
            onTimeout = { callId, peerHexId, wasIncoming ->
                handleCallTimeout(callId, peerHexId, wasIncoming)
            }
        )
        scope.launch {
            ensureInitialized()
        }
        observeMeshLifecycle()
        observeLinkEvents()
        observeMeshEvents()
        observeVoiceCallPowerMode()
    }

    private fun observeVoiceCallPowerMode() {
        scope.launch {
            voiceCallManager.callState.collect { call ->
                session.setHighThroughputMode(call is VoiceCallState.Active)
            }
        }
    }

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        dao.observeMessages(conversationId)

    suspend fun ensureInitialized() = initMutex.withLock {
        val localPeerId = session.getOrCreateLocalPeerId()
        BitChatInitialData.ensureCampusBroadcastChannel(dao)
        val self = dao.getSelfUser()
        if (self != null && self.peerHexId != localPeerId.value) {
            dao.upsertPeer(self.copy(peerHexId = localPeerId.value))
        }
        _initialized.value = true
    }

    // -------------------------------------------------------------------------
    // Outbound Real Actions (UI -> Room + Real BLE Mesh)
    // -------------------------------------------------------------------------

    suspend fun updateSelfProfile(fullName: String, roleLabel: String, campus: String): ActionResult {
        ensureInitialized()
        val cleanName = fullName.trim()
        if (cleanName.isEmpty()) return ActionResult.Error("Please enter your name")
        val cleanRole = roleLabel.trim().ifEmpty { "Student" }
        val cleanCampus = campus.trim().ifEmpty { "JSSATE Bengaluru" }
        val initials = computeInitials(cleanName)
        val localPeer = session.getOrCreateLocalPeerId()

        val existing = dao.getSelfUser()
        val updated = (existing ?: PeerEntity(
            id = "me",
            peerHexId = localPeer.value,
            fullName = cleanName,
            initials = initials,
            avatarColor = "avatar-me",
            roleLabel = cleanRole,
            campus = cleanCampus,
            statusLabel = "Active now",
            isSelf = true,
            isNearby = true,
            isBleConnected = false,
            signalBars = 5
        )).copy(
            peerHexId = localPeer.value,
            fullName = cleanName,
            initials = initials,
            roleLabel = cleanRole,
            campus = cleanCampus
        )
        dao.upsertPeer(updated)
        broadcastOwnProfile()
        return ActionResult.Success("Profile saved")
    }

    suspend fun renamePeerOrConversation(conversationId: String, newName: String): ActionResult {
        ensureInitialized()
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return ActionResult.Error("Name cannot be empty")
        val conv = dao.getConversationById(conversationId)
            ?: return ActionResult.Error("Conversation not found")
        val initials = computeInitials(cleanName)
        dao.upsertConversation(conv.copy(title = cleanName, initials = initials))
        conv.peerHexId?.let { hex ->
            dao.getPeerByHexId(hex)?.let { peer ->
                dao.upsertPeer(peer.copy(fullName = cleanName, initials = initials))
            }
        }
        if (isCustomPrivateGroup(conv)) {
            val self = dao.getSelfUser()
            val localPeer = session.getOrCreateLocalPeerId()
            val members = parseGroupMembers(conv.memberListJson)
            val now = System.currentTimeMillis()
            dao.insertMessage(
                MessageEntity(
                    conversationId = conversationId,
                    entryType = "relay_notice",
                    relayLabel = "${self?.fullName ?: "You"} renamed the group to \"$cleanName\"",
                    createdAt = now
                )
            )
            sendGroupSyncToMembers(
                groupId = conv.id,
                title = cleanName,
                avatarColor = conv.avatarColor,
                creatorPeerHexId = localPeer.value,
                members = members,
                updatedAtEpochMs = now,
                action = "rename",
                actorName = self?.fullName ?: "You",
                targetPeerHexes = members.map { it.peerHexId }.filter { it != localPeer.value }
            )
        }
        return ActionResult.Success("Renamed to $cleanName")
    }

    suspend fun createGroup(title: String, memberPeerHexIds: List<String>): Pair<String?, ActionResult> {
        ensureInitialized()
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null to ActionResult.Error("Enter a group name")
        val self = dao.getSelfUser()
            ?: return null to ActionResult.Error("Complete your profile setup first")
        val localPeer = session.getOrCreateLocalPeerId()

        val members = mutableListOf(
            GroupMemberItem(
                peerHexId = localPeer.value,
                fullName = self.fullName,
                initials = self.initials,
                avatarColor = self.avatarColor
            )
        )
        val seenHexes = mutableSetOf(localPeer.value)
        for (rawHex in memberPeerHexIds) {
            val hex = rawHex.trim().lowercase(Locale.ROOT)
            if (hex.isEmpty() || !seenHexes.add(hex)) continue
            val peer = dao.getPeerByHexId(hex)
            val shortTag = hex.take(6).uppercase(Locale.ROOT)
            members.add(
                GroupMemberItem(
                    peerHexId = hex,
                    fullName = peer?.fullName ?: "Peer $shortTag",
                    initials = peer?.initials ?: shortTag.take(2),
                    avatarColor = peer?.avatarColor ?: avatarColorForPeer(hex)
                )
            )
        }

        val now = System.currentTimeMillis()
        val groupId = "grp-${UUID.randomUUID().toString().take(8)}"
        val initials = computeInitials(cleanTitle)
        val color = avatarColorForPeer(groupId)
        val membersJson = encodeGroupMembers(members)
        val roleText = formatGroupMemberNames(members)

        dao.upsertConversation(
            ConversationEntity(
                id = groupId,
                peerHexId = null,
                title = cleanTitle,
                initials = initials,
                avatarColor = color,
                roleLabel = roleText,
                statusLabel = groupStatusLabel(members.size),
                isGroup = true,
                memberCount = members.size,
                unread = false,
                lastMessagePreview = "Group created · ${members.size} member${if (members.size == 1) "" else "s"}",
                displayTime = formatShortTime(now),
                relaySummary = groupRelaySummary(members.size),
                relayHopsJson = json.encodeToString(
                    members.map { RelayHopItem(it.fullName, it.initials, isRelay = false) }
                ),
                memberListJson = membersJson,
                lastActivityAt = now
            )
        )

        dao.insertMessage(
            MessageEntity(
                conversationId = groupId,
                entryType = "relay_notice",
                relayLabel = "${self.fullName} created group \"$cleanTitle\" (${members.size} member${if (members.size == 1) "" else "s"})",
                createdAt = now
            )
        )

        val otherHexes = members.map { it.peerHexId }.filter { it != localPeer.value }
        val sentCount = sendGroupSyncToMembers(
            groupId = groupId,
            title = cleanTitle,
            avatarColor = color,
            creatorPeerHexId = localPeer.value,
            members = members,
            updatedAtEpochMs = now,
            action = "create",
            actorName = self.fullName,
            targetPeerHexes = otherHexes
        )
        recordActivity("Group created", "\"$cleanTitle\" (${members.size} members, synced to $sentCount)")

        val msg = when {
            otherHexes.isEmpty() -> "Created \"$cleanTitle\" — add people anytime from group info"
            sentCount == otherHexes.size -> "Created \"$cleanTitle\" and invited $sentCount classmate${if (sentCount == 1) "" else "s"} (E2EE)"
            sentCount > 0 -> "Created \"$cleanTitle\" · invited $sentCount/${otherHexes.size} now, rest will sync on BLE connect"
            else -> "Created \"$cleanTitle\" · invites will sync automatically when members connect"
        }
        return groupId to ActionResult.Success(msg)
    }

    suspend fun addMembersToGroup(conversationId: String, newPeerHexIds: List<String>): ActionResult {
        ensureInitialized()
        val conv = dao.getConversationById(conversationId)
            ?: return ActionResult.Error("Group not found")
        if (!isCustomPrivateGroup(conv)) {
            return ActionResult.Error("Cannot modify members of this conversation")
        }
        val self = dao.getSelfUser()
            ?: return ActionResult.Error("Complete your profile setup first")
        val localPeer = session.getOrCreateLocalPeerId()

        val existingMembers = parseGroupMembers(conv.memberListJson).toMutableList()
        val seen = existingMembers.map { it.peerHexId }.toMutableSet()
        if (seen.add(localPeer.value)) {
            existingMembers.add(
                0,
                GroupMemberItem(localPeer.value, self.fullName, self.initials, self.avatarColor)
            )
        }

        val addedNames = mutableListOf<String>()
        for (rawHex in newPeerHexIds) {
            val hex = rawHex.trim().lowercase(Locale.ROOT)
            if (hex.isEmpty() || !seen.add(hex)) continue
            val peer = dao.getPeerByHexId(hex)
            val shortTag = hex.take(6).uppercase(Locale.ROOT)
            val displayName = peer?.fullName ?: "Peer $shortTag"
            existingMembers.add(
                GroupMemberItem(
                    peerHexId = hex,
                    fullName = displayName,
                    initials = peer?.initials ?: shortTag.take(2),
                    avatarColor = peer?.avatarColor ?: avatarColorForPeer(hex)
                )
            )
            addedNames.add(displayName)
        }

        if (addedNames.isEmpty()) {
            return ActionResult.Error("Selected people are already in this group")
        }

        val now = System.currentTimeMillis()
        dao.upsertConversation(
            conv.copy(
                memberCount = existingMembers.size,
                memberListJson = encodeGroupMembers(existingMembers),
                roleLabel = formatGroupMemberNames(existingMembers),
                statusLabel = groupStatusLabel(existingMembers.size),
                relaySummary = groupRelaySummary(existingMembers.size),
                relayHopsJson = json.encodeToString(
                    existingMembers.map { RelayHopItem(it.fullName, it.initials, isRelay = false) }
                ),
                lastActivityAt = now
            )
        )
        dao.insertMessage(
            MessageEntity(
                conversationId = conversationId,
                entryType = "relay_notice",
                relayLabel = "${self.fullName} added ${addedNames.joinToString(", ")}",
                createdAt = now
            )
        )

        val otherHexes = existingMembers.map { it.peerHexId }.filter { it != localPeer.value }
        sendGroupSyncToMembers(
            groupId = conv.id,
            title = conv.title,
            avatarColor = conv.avatarColor,
            creatorPeerHexId = localPeer.value,
            members = existingMembers,
            updatedAtEpochMs = now,
            action = "update",
            actorName = self.fullName,
            targetPeerHexes = otherHexes
        )
        recordActivity("Group updated", "Added ${addedNames.joinToString(", ")} to ${conv.title}")
        return ActionResult.Success("Added ${addedNames.joinToString(", ")} to ${conv.title}")
    }

    suspend fun leaveGroup(conversationId: String): ActionResult {
        ensureInitialized()
        val conv = dao.getConversationById(conversationId)
            ?: return ActionResult.Error("Group not found")
        if (!isCustomPrivateGroup(conv)) {
            return ActionResult.Error("Cannot leave the campus broadcast channel")
        }
        val self = dao.getSelfUser()
        val localPeer = session.getOrCreateLocalPeerId()
        val remaining = parseGroupMembers(conv.memberListJson)
            .filter { it.peerHexId != localPeer.value }

        if (remaining.isNotEmpty()) {
            sendGroupSyncToMembers(
                groupId = conv.id,
                title = conv.title,
                avatarColor = conv.avatarColor,
                creatorPeerHexId = localPeer.value,
                members = remaining,
                updatedAtEpochMs = System.currentTimeMillis(),
                action = "leave",
                actorName = self?.fullName ?: "A member",
                targetPeerHexes = remaining.map { it.peerHexId }
            )
        }
        dao.deleteMessagesForConversation(conversationId)
        dao.deleteConversation(conversationId)
        recordActivity("Left group", "Left \"${conv.title}\"")
        return ActionResult.Success("Left \"${conv.title}\"")
    }

    suspend fun retryMessage(messageId: Long): ActionResult {
        ensureInitialized()
        val msg = dao.getMessageById(messageId)
            ?: return ActionResult.Error("Message not found")
        if (msg.senderId != "me" || msg.entryType != "message") {
            return ActionResult.Error("Only outgoing messages can be retried")
        }
        val conv = dao.getConversationById(msg.conversationId)
            ?: return ActionResult.Error("Conversation not found")
        val self = dao.getSelfUser()
            ?: return ActionResult.Error("Complete your profile setup first")

        if (!session.isRunning() || session.readyPeers().isEmpty()) {
            return ActionResult.Error("No active BLE peer connected yet")
        }

        val attachmentFile = msg.attachmentLocalPath?.let { File(it) }?.takeIf { it.exists() && it.isFile }
        val attachmentBytes = attachmentFile?.let { file ->
            withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
        }?.takeIf { it.size <= MAX_BLE_FILE_BYTES }
        val attachmentTransferId = if (attachmentBytes != null && msg.attachmentName != null) {
            "att-${UUID.randomUUID().toString().take(8)}"
        } else {
            null
        }
        val attachmentTotalChunks = if (attachmentBytes != null) {
            computeChunkCount(attachmentBytes.size)
        } else {
            0
        }

        val clientMsgId = if (isCustomPrivateGroup(conv)) {
            msg.packetId ?: "gmsg-${UUID.randomUUID().toString().take(12)}"
        } else {
            null
        }
        val payload = MeshAppPayload.Chat(
            conversationId = if (conv.isGroup) conv.id else (self.peerHexId ?: "me"),
            isGroup = conv.isGroup,
            groupTitle = if (conv.isGroup) conv.title else null,
            senderName = self.fullName,
            senderInitials = self.initials,
            senderColor = self.avatarColor,
            text = msg.body.orEmpty(),
            attachmentName = msg.attachmentName,
            attachmentBadge = msg.attachmentBadge,
            attachmentSizeLabel = msg.attachmentSizeLabel,
            sentAtEpochMs = msg.createdAt,
            attachmentTransferId = attachmentTransferId,
            attachmentMimeType = attachmentFile?.let { inferMimeType(it.name, null) },
            attachmentTotalChunks = attachmentTotalChunks,
            clientMessageId = clientMsgId
        )

        if (isCustomPrivateGroup(conv)) {
            val result = sendE2eeGroupChatPayload(
                conv = conv,
                payload = payload,
                attachmentTransferId = attachmentTransferId,
                attachmentBytes = attachmentBytes,
                existingMessageId = msg.id
            )
            if (result.sentKeys.isEmpty()) {
                return ActionResult.Error(result.errorMessage ?: "Could not reach any group members yet")
            }
            val anyAcked = result.sentKeys.any { earlyAcks.remove(it) }
            val status = if (anyAcked) "delivered" else "relayed"
            dao.updateMessagePacketAndStatus(msg.id, clientMsgId ?: result.sentKeys.first(), status)
            return ActionResult.Success(
                "Resent E2E encrypted to ${result.sentKeys.size} group member${if (result.sentKeys.size == 1) "" else "s"}"
            )
        }

        val directTarget: PeerId?
        val msgKey = if (conv.isGroup) {
            directTarget = null
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
        } else {
            val targetPeer = conv.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
                ?: return ActionResult.Error("Peer ID unavailable")
            directTarget = targetPeer
            when (val wrapped = wrapForDirectPeer(targetPeer, payload)) {
                is E2eeWrapResult.Encrypted -> session.sendMessage(targetPeer, wrapped.wireBytes)
                E2eeWrapResult.MissingRecipientKey -> {
                    sendOwnProfileTo(targetPeer)
                    return ActionResult.Error("Syncing peer's encryption key — try again in a moment")
                }
                is E2eeWrapResult.Failed -> {
                    return ActionResult.Error("Encryption failed: ${wrapped.reason}")
                }
            }
        } ?: return ActionResult.Error("BLE mesh is not running")

        if (attachmentTransferId != null && attachmentBytes != null) {
            scope.launch {
                streamFileChunks(
                    transferId = attachmentTransferId,
                    bytes = attachmentBytes,
                    destination = directTarget
                )
            }
        }

        val keyHex = msgKey.toString()
        val status = if (earlyAcks.remove(keyHex)) "delivered" else "relayed"
        dao.updateMessagePacketAndStatus(msg.id, keyHex, status)
        return ActionResult.Success(
            if (conv.isGroup) "Resent over BLE mesh" else "Resent E2E encrypted over BLE mesh"
        )
    }

    suspend fun markConversationRead(conversationId: String) {
        dao.markConversationRead(conversationId)
    }

    suspend fun startOrOpenPeerConversation(peerHexId: String): String {
        ensureInitialized()
        val normalized = peerHexId.lowercase(Locale.ROOT)
        val existingPeer = dao.getPeerByHexId(normalized)
        val existingConv = dao.getConversationByPeerHexId(normalized)
            ?: existingPeer?.let { dao.getConversationById(it.id) }
        if (existingConv != null) return existingConv.id

        val shortTag = normalized.take(6).uppercase(Locale.ROOT)
        val convId = existingPeer?.id ?: "peer-$normalized"
        val title = existingPeer?.fullName ?: "Peer $shortTag"
        val initials = existingPeer?.initials ?: shortTag.take(2)
        val color = existingPeer?.avatarColor ?: avatarColorForPeer(normalized)
        val role = existingPeer?.roleLabel ?: "Nearby BLE Mesh Peer"

        dao.upsertConversation(
            ConversationEntity(
                id = convId,
                peerHexId = normalized,
                title = title,
                initials = initials,
                avatarColor = color,
                roleLabel = role,
                statusLabel = if (existingPeer?.isBleConnected == true) "BLE Connected" else "Offline",
                isGroup = false,
                memberCount = 2,
                unread = false,
                lastMessagePreview = "Connected over Bluetooth LE mesh",
                displayTime = "Just now",
                relaySummary = "Direct BLE mesh link",
                relayHopsJson = json.encodeToString(
                    listOf(
                        RelayHopItem("You", dao.getSelfUser()?.initials ?: "ME", false),
                        RelayHopItem(title, initials, false)
                    )
                ),
                lastActivityAt = System.currentTimeMillis()
            )
        )
        return convId
    }

    suspend fun sendChatMessage(
        conversationId: String,
        text: String,
        attachment: PickedLocalFile? = null
    ): ActionResult {
        ensureInitialized()
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachment == null) {
            return ActionResult.Error("Write a message or attach a file")
        }

        val conv = dao.getConversationById(conversationId)
            ?: return ActionResult.Error("Conversation not found")
        val self = dao.getSelfUser()
            ?: return ActionResult.Error("Complete your profile setup first")

        val now = System.currentTimeMillis()
        val displayTime = formatShortTime(now)

        val attachmentBytes = if (attachment != null) {
            val bytes = readPickedFileBytes(attachment)
                ?: return ActionResult.Error("Could not read ${attachment.name}")
            if (bytes.size > MAX_BLE_FILE_BYTES) {
                return ActionResult.Error(
                    "Attachment exceeds ${formatFileSize(MAX_BLE_FILE_BYTES.toLong())} BLE transfer limit"
                )
            }
            bytes
        } else {
            null
        }
        val savedAttachmentPath = if (attachment != null && attachmentBytes != null) {
            saveRawBytesToFilesDir(attachment.name, attachmentBytes).absolutePath
        } else {
            null
        }
        val actualAttachmentSize = attachmentBytes?.size?.toLong() ?: attachment?.sizeBytes ?: 0L
        val attachmentBadge = attachment?.let { fileExtensionBadge(it.name) }
        val attachmentSizeLabel = attachment?.let { "${formatFileSize(actualAttachmentSize)} · Tap to open" }
        val attachmentTransferId = if (attachmentBytes != null) {
            "att-${UUID.randomUUID().toString().take(8)}"
        } else {
            null
        }
        val attachmentTotalChunks = if (attachmentBytes != null) {
            computeChunkCount(attachmentBytes.size)
        } else {
            0
        }

        val isPrivateGroup = isCustomPrivateGroup(conv)
        val clientMsgId = if (isPrivateGroup) "gmsg-${UUID.randomUUID().toString().take(12)}" else null
        val payload = MeshAppPayload.Chat(
            conversationId = if (conv.isGroup) conv.id else (self.peerHexId ?: "me"),
            isGroup = conv.isGroup,
            groupTitle = if (conv.isGroup) conv.title else null,
            senderName = self.fullName,
            senderInitials = self.initials,
            senderColor = self.avatarColor,
            text = trimmed,
            attachmentName = attachment?.name,
            attachmentBadge = attachmentBadge,
            attachmentSizeLabel = attachmentSizeLabel,
            sentAtEpochMs = now,
            attachmentTransferId = attachmentTransferId,
            attachmentMimeType = attachment?.mimeType,
            attachmentTotalChunks = attachmentTotalChunks,
            clientMessageId = clientMsgId
        )

        val encoded = try {
            MeshAppPayloadCodec.encode(payload)
        } catch (e: IllegalArgumentException) {
            return ActionResult.Error("Message is too long for a single BLE packet")
        }
        var packetIdHex: String? = clientMsgId
        var groupSentKeys: List<String> = emptyList()
        var deliveryStatus = "queued"
        var feedback = "Queued offline — will send when BLE peers connect"

        if (session.isRunning()) {
            val connectedCount = session.readyPeers().size
            if (isPrivateGroup) {
                if (connectedCount > 0) {
                    val groupResult = sendE2eeGroupChatPayload(
                        conv = conv,
                        payload = payload,
                        attachmentTransferId = attachmentTransferId,
                        attachmentBytes = attachmentBytes
                    )
                    groupSentKeys = groupResult.sentKeys
                    if (groupResult.sentKeys.isNotEmpty()) {
                        deliveryStatus = if (groupResult.sentKeys.any { earlyAcks.remove(it) }) {
                            "delivered"
                        } else {
                            "relayed"
                        }
                        val n = groupResult.sentKeys.size
                        feedback = if (attachmentBytes != null) {
                            "Sent E2E encrypted message + file to $n group member${if (n == 1) "" else "s"}"
                        } else {
                            "Sent E2E encrypted to $n group member${if (n == 1) "" else "s"}"
                        }
                        recordActivity("E2EE group chat", "Sent to ${conv.title} ($n member(s))")
                    } else if (groupResult.missingKeys > 0) {
                        deliveryStatus = "queued"
                        feedback = "Syncing group members' encryption keys — queued & will send E2E encrypted"
                    } else if (groupResult.totalOtherMembers == 0) {
                        deliveryStatus = "delivered"
                        feedback = "Saved in group — add members from group info to share over BLE"
                    }
                }
            } else if (conv.isGroup) {
                if (connectedCount > 0) {
                    packetIdHex = session.sendBroadcast(encoded)?.toString()
                    deliveryStatus = "relayed"
                    feedback = if (attachmentBytes != null) {
                        "Broadcast message + file to $connectedCount BLE peer${if (connectedCount == 1) "" else "s"}"
                    } else {
                        "Broadcast to $connectedCount BLE peer${if (connectedCount == 1) "" else "s"}"
                    }
                    recordActivity("Broadcast chat", "Sent to ${conv.title} ($connectedCount peer(s))")
                    if (attachmentTransferId != null && attachmentBytes != null) {
                        scope.launch {
                            streamFileChunks(
                                transferId = attachmentTransferId,
                                bytes = attachmentBytes,
                                destination = null
                            )
                        }
                    }
                }
            } else {
                val targetPeer = conv.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
                if (targetPeer != null && targetPeer != PeerId.BROADCAST && connectedCount > 0) {
                    when (val wrapped = wrapForDirectPeer(targetPeer, payload)) {
                        is E2eeWrapResult.Encrypted -> {
                            packetIdHex = session.sendMessage(targetPeer, wrapped.wireBytes)?.toString()
                            deliveryStatus = "relayed"
                            feedback = if (attachmentBytes != null) {
                                "Sent E2E encrypted message + file over BLE mesh"
                            } else {
                                "Sent E2E encrypted over BLE mesh — awaiting ACK"
                            }
                            recordActivity(
                                "E2EE BLE message sent",
                                "To ${conv.title} (${targetPeer.value.take(8)}…)"
                            )
                            if (attachmentTransferId != null && attachmentBytes != null) {
                                scope.launch {
                                    streamFileChunks(
                                        transferId = attachmentTransferId,
                                        bytes = attachmentBytes,
                                        destination = targetPeer
                                    )
                                }
                            }
                        }

                        E2eeWrapResult.MissingRecipientKey -> {
                            // Never fall back to plaintext on private multi-hop chats:
                            // request the peer's public key and keep the message queued.
                            sendOwnProfileTo(targetPeer)
                            deliveryStatus = "queued"
                            feedback = "Syncing ${conv.title}'s encryption key — queued & will send E2E encrypted"
                            recordActivity(
                                "E2EE key requested",
                                "Queued message for ${conv.title} until key syncs"
                            )
                        }

                        is E2eeWrapResult.Failed -> {
                            return ActionResult.Error("Could not encrypt message: ${wrapped.reason}")
                        }
                    }
                }
            }
        }

        val resolvedDeliveryStatus = if (!isPrivateGroup && packetIdHex != null && earlyAcks.remove(packetIdHex)) {
            "delivered"
        } else {
            deliveryStatus
        }

        val insertedMsgId = dao.insertMessage(
            MessageEntity(
                packetId = packetIdHex ?: UUID.randomUUID().toString(),
                conversationId = conversationId,
                senderId = "me",
                senderName = self.fullName,
                entryType = "message",
                body = trimmed.ifEmpty { null },
                hasAttachment = attachment != null,
                attachmentName = attachment?.name,
                attachmentBadge = attachmentBadge,
                attachmentSizeLabel = attachmentSizeLabel,
                attachmentLocalPath = savedAttachmentPath,
                deliveryStatus = resolvedDeliveryStatus,
                displayTime = displayTime,
                createdAt = now
            )
        )
        if (isPrivateGroup && groupSentKeys.isNotEmpty()) {
            for (k in groupSentKeys) {
                if (earlyAcks.remove(k)) {
                    dao.updateMessageDeliveryStatusById(insertedMsgId, "delivered")
                } else {
                    groupPacketToMessageId[k] = insertedMsgId
                }
            }
        }

        val preview = trimmed.ifEmpty { "Shared ${attachment?.name ?: "file"}" }
        dao.updateConversationPreview(
            conversationId = conversationId,
            preview = preview,
            displayTime = "Just now",
            lastActivityAt = now,
            unread = false
        )
        return ActionResult.Success(feedback)
    }

    suspend fun postAnnouncement(tag: String, title: String, body: String): ActionResult {
        ensureInitialized()
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        if (cleanTitle.isEmpty() || cleanBody.isEmpty()) {
            return ActionResult.Error("Title and details are required")
        }
        val self = dao.getSelfUser()
            ?: return ActionResult.Error("Complete your profile setup first")

        val now = System.currentTimeMillis()
        val remoteId = "ann-${UUID.randomUUID()}"

        dao.insertAnnouncement(
            AnnouncementEntity(
                remoteId = remoteId,
                tag = tag,
                title = cleanTitle,
                body = cleanBody,
                authorId = "me",
                authorName = self.fullName,
                authorInitials = self.initials,
                authorColor = self.avatarColor,
                featured = false,
                displayDate = formatShortTime(now),
                createdAt = now
            )
        )

        if (session.isRunning() && session.readyPeers().isNotEmpty()) {
            val payload = MeshAppPayload.Announcement(
                remoteId = remoteId,
                tag = tag,
                title = cleanTitle,
                body = cleanBody,
                authorName = self.fullName,
                authorInitials = self.initials,
                authorColor = self.avatarColor,
                createdAtEpochMs = now
            )
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            recordActivity("Announcement broadcast", "\"$cleanTitle\" flooded to ${session.readyPeers().size} peer(s)")
            return ActionResult.Success("Broadcast across BLE mesh")
        }
        return ActionResult.Success("Saved locally — will sync automatically when BLE peers connect")
    }

    suspend fun shareNote(
        category: String,
        title: String,
        description: String,
        pickedFile: PickedLocalFile?
    ): ActionResult {
        ensureInitialized()
        val cleanTitle = title.trim()
        val cleanDesc = description.trim()
        if (cleanTitle.isEmpty() || cleanDesc.isEmpty()) {
            return ActionResult.Error("Title and description are required")
        }
        val self = dao.getSelfUser()
            ?: return ActionResult.Error("Complete your profile setup first")

        val noteFileBytes = if (pickedFile != null) {
            val bytes = readPickedFileBytes(pickedFile)
                ?: return ActionResult.Error("Could not read ${pickedFile.name}")
            if (bytes.size > MAX_BLE_FILE_BYTES) {
                return ActionResult.Error(
                    "Note attachment exceeds ${formatFileSize(MAX_BLE_FILE_BYTES.toLong())} BLE transfer limit"
                )
            }
            bytes
        } else {
            null
        }

        val now = System.currentTimeMillis()
        val remoteId = "note-${UUID.randomUUID()}"
        val savedPath = if (pickedFile != null && noteFileBytes != null) {
            saveRawBytesToFilesDir(pickedFile.name, noteFileBytes).absolutePath
        } else {
            null
        }
        val sizeBytes = noteFileBytes?.size?.toLong() ?: cleanDesc.toByteArray().size.toLong()
        val sizeLabel = formatFileSize(sizeBytes)
        val totalChunks = if (noteFileBytes != null) computeChunkCount(noteFileBytes.size) else 0

        dao.insertNote(
            SharedNoteEntity(
                remoteId = remoteId,
                category = category,
                title = cleanTitle,
                description = cleanDesc,
                noteType = "Shared note",
                authorId = "me",
                authorName = self.fullName,
                authorInitials = self.initials,
                authorColor = self.avatarColor,
                fileName = pickedFile?.name,
                mimeType = pickedFile?.mimeType,
                sizeBytes = sizeBytes,
                sizeLabel = sizeLabel,
                localFilePath = savedPath,
                availableOffline = true,
                displayDate = formatShortTime(now),
                createdAt = now
            )
        )

        if (session.isRunning() && session.readyPeers().isNotEmpty()) {
            val payload = MeshAppPayload.SharedNote(
                remoteId = remoteId,
                category = category,
                title = cleanTitle,
                description = cleanDesc,
                noteType = "Shared note",
                authorName = self.fullName,
                authorInitials = self.initials,
                authorColor = self.avatarColor,
                fileName = pickedFile?.name,
                mimeType = pickedFile?.mimeType,
                sizeBytes = sizeBytes,
                sizeLabel = sizeLabel,
                createdAtEpochMs = now,
                totalChunks = totalChunks
            )
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            if (noteFileBytes != null && totalChunks > 0) {
                scope.launch {
                    delay(250L)
                    streamFileChunks(
                        transferId = remoteId,
                        bytes = noteFileBytes,
                        destination = null
                    )
                }
            }
            recordActivity(
                "Study note broadcast",
                "\"$cleanTitle\"${if (totalChunks > 0) " + file ($totalChunks chunks)" else ""} -> ${session.readyPeers().size} peer(s)"
            )
            return ActionResult.Success(
                if (totalChunks > 0) "Shared note + file broadcast across BLE mesh"
                else "Shared note broadcast across BLE mesh"
            )
        }
        return ActionResult.Success("Saved locally — will sync automatically when BLE peers connect")
    }

    suspend fun requestNoteFileDownload(remoteId: String): ActionResult {
        ensureInitialized()
        val note = dao.getNoteByRemoteId(remoteId)
            ?: return ActionResult.Error("Note not found")
        if (note.availableOffline && !note.localFilePath.isNullOrBlank()) {
            return openLocalFile(note.localFilePath, note.mimeType)
        }
        if (note.fileName.isNullOrBlank()) {
            return ActionResult.Success("\"${note.title}\" has no attached file")
        }
        if (!session.isRunning() || session.readyPeers().isEmpty()) {
            return ActionResult.Error("Connect to a nearby BLE peer in the Mesh tab to finish downloading \"${note.fileName}\"")
        }

        val existingBuffer = incomingBuffers[remoteId]
        val expectedTotal = existingBuffer?.totalChunks?.takeIf { it > 0 }
            ?: computeChunkCount(note.sizeBytes.toInt().coerceAtLeast(1))
        registerIncomingTarget(
            transferId = remoteId,
            fileName = note.fileName,
            totalChunks = expectedTotal,
            target = IncomingChunkTarget.SharedNoteFile(remoteId)
        )
        val buffer = incomingBuffers[remoteId]
        val received = buffer?.chunks?.size ?: 0
        if (received >= expectedTotal && buffer != null) {
            tryFinalizeIncomingBuffer(remoteId, buffer)
            return ActionResult.Success("\"${note.fileName}\" saved offline!")
        }

        updateNoteProgress(remoteId, received, expectedTotal)
        sendMissingChunksRequest(remoteId, expectedTotal, buffer?.chunks?.keys?.toSet().orEmpty())
        scheduleNoteRecoveryWatchdog(remoteId)
        return ActionResult.Success(
            if (received > 0) "Requesting remaining ${expectedTotal - received} chunk(s) of \"${note.fileName}\" over BLE…"
            else "Requesting \"${note.fileName}\" over Bluetooth LE…"
        )
    }

    suspend fun sendFilesToPeer(peerId: String, files: List<PickedLocalFile>): ActionResult {
        ensureInitialized()
        if (files.isEmpty()) return ActionResult.Error("Select at least one file")
        val self = dao.getSelfUser() ?: return ActionResult.Error("Complete your profile setup first")
        val peer = dao.getPeerById(peerId) ?: dao.getPeerByHexId(peerId)
            ?: return ActionResult.Error("Selected peer not found")

        if (!session.isRunning()) {
            return ActionResult.Error("Start the Bluetooth LE Mesh in the Mesh tab first")
        }

        val targetPeerId = peer.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
        if (targetPeerId == null || session.readyPeers().isEmpty()) {
            return ActionResult.Error("No active Bluetooth LE mesh peers connected right now")
        }

        if (peer.publicKeyBase64.isNullOrBlank()) {
            sendOwnProfileTo(targetPeerId)
            return ActionResult.Error(
                "Syncing ${peer.fullName}'s encryption key first — try again in a moment"
            )
        }

        var sentOffers = 0
        val skippedNames = mutableListOf<String>()

        for (file in files) {
            val rawBytes = readPickedFileBytes(file)
            if (rawBytes == null) {
                skippedNames.add("${file.name} (unreadable)")
                continue
            }
            if (rawBytes.size > MAX_BLE_FILE_BYTES) {
                skippedNames.add("${file.name} (>${formatFileSize(MAX_BLE_FILE_BYTES.toLong())})")
                continue
            }

            val now = System.currentTimeMillis()
            val transferId = "out-${UUID.randomUUID().toString().take(8)}"
            val localCopyPath = saveRawBytesToFilesDir(file.name, rawBytes).absolutePath
            val fileItems = listOf(TransferFileItem(file.name, rawBytes.size.toLong(), file.mimeType))
            val totalChunks = computeChunkCount(rawBytes.size)

            val offer = MeshAppPayload.FileOffer(
                transferId = transferId,
                fileName = file.name,
                mimeType = file.mimeType,
                sizeBytes = rawBytes.size.toLong(),
                totalChunks = totalChunks,
                senderName = self.fullName,
                senderInitials = self.initials,
                senderColor = self.avatarColor,
                createdAtEpochMs = now
            )
            when (val wrapped = wrapForDirectPeer(targetPeerId, offer)) {
                is E2eeWrapResult.Encrypted -> {
                    dao.upsertTransfer(
                        FileTransferEntity(
                            id = transferId,
                            direction = "outgoing",
                            peerId = peer.id,
                            peerHexId = peer.peerHexId,
                            peerName = peer.fullName,
                            peerInitials = peer.initials,
                            peerColor = peer.avatarColor,
                            filesJson = json.encodeToString(fileItems),
                            status = "sending",
                            progress = 0,
                            localFilePath = localCopyPath,
                            displayTime = formatShortTime(now),
                            createdAt = now
                        )
                    )
                    outgoingFiles[transferId] = OutgoingPendingFile(
                        destination = targetPeerId,
                        fileName = file.name,
                        bytes = rawBytes
                    )
                    session.sendMessage(targetPeerId, wrapped.wireBytes)
                    sentOffers++
                    recordActivity("E2EE file offer sent", "${file.name} ($totalChunks chunks) -> ${peer.fullName}")
                }

                E2eeWrapResult.MissingRecipientKey -> {
                    sendOwnProfileTo(targetPeerId)
                    return ActionResult.Error("Syncing ${peer.fullName}'s encryption key — try again shortly")
                }

                is E2eeWrapResult.Failed -> {
                    skippedNames.add("${file.name} (${wrapped.reason})")
                }
            }
        }

        if (sentOffers == 0) {
            return ActionResult.Error("Could not send files: ${skippedNames.joinToString(", ")}")
        }
        val baseMsg = if (sentOffers == 1) {
            "Encrypted offer sent to ${peer.fullName} — waiting for acceptance"
        } else {
            "$sentOffers encrypted file offers sent to ${peer.fullName}"
        }
        val fullMsg = if (skippedNames.isEmpty()) baseMsg else "$baseMsg (skipped: ${skippedNames.joinToString(", ")})"
        return ActionResult.Success(fullMsg)
    }

    suspend fun respondToIncomingTransfer(transferId: String, accept: Boolean): ActionResult {
        val transfer = dao.getTransferById(transferId)
            ?: return ActionResult.Error("Transfer not found")
        if (transfer.status != "waiting") return ActionResult.Error("Transfer already handled")

        val peerId = transfer.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
            ?: return ActionResult.Error("Sender peer ID unavailable")

        if (!session.isRunning()) {
            return ActionResult.Error("Start Bluetooth LE Mesh to receive files")
        }

        val response = MeshAppPayload.FileResponse(transferId = transferId, accepted = accept)
        when (val wrapped = wrapForDirectPeer(peerId, response)) {
            is E2eeWrapResult.Encrypted -> {
                session.sendMessage(peerId, wrapped.wireBytes)
            }
            E2eeWrapResult.MissingRecipientKey -> {
                sendOwnProfileTo(peerId)
                return ActionResult.Error("Syncing sender's encryption key — try again in a moment")
            }
            is E2eeWrapResult.Failed -> {
                return ActionResult.Error("Could not encrypt response: ${wrapped.reason}")
            }
        }
        if (accept) {
            dao.updateTransferStatus(transferId, "sending", 5, formatShortTime(System.currentTimeMillis()))
            recordActivity("Transfer accepted", "Receiving encrypted files from ${transfer.peerName}")
            return ActionResult.Success("Accepted — receiving encrypted chunks over BLE…")
        } else {
            incomingBuffers.remove(transferId)
            dao.updateTransferStatus(transferId, "declined", 0, formatShortTime(System.currentTimeMillis()))
            recordActivity("Transfer declined", "Declined transfer from ${transfer.peerName}")
            return ActionResult.Success("Transfer declined")
        }
    }

    suspend fun clearCompletedTransfers() {
        dao.clearCompletedTransfers()
    }

    suspend fun deleteConversation(conversationId: String): ActionResult {
        ensureInitialized()
        val conv = dao.getConversationById(conversationId)
            ?: return ActionResult.Error("Chat not found")
        val msgs = dao.getMessagesForConversation(conversationId)
        msgs.forEach { msg -> deleteLocalFileIfOwned(msg.attachmentLocalPath) }
        dao.deleteMessagesForConversation(conversationId)

        if (conversationId == BitChatInitialData.CAMPUS_BROADCAST_ID) {
            dao.updateConversationPreview(
                conversationId = conversationId,
                preview = "Chat cleared",
                displayTime = "",
                lastActivityAt = System.currentTimeMillis(),
                unread = false
            )
            recordActivity("Chat cleared", "Cleared messages in ${conv.title}")
            return ActionResult.Success("Cleared messages in ${conv.title}")
        }

        dao.deleteConversation(conversationId)
        recordActivity("Chat deleted", "Deleted \"${conv.title}\"")
        return ActionResult.Success("Deleted chat \"${conv.title}\"")
    }

    suspend fun deleteMessage(messageId: Long): ActionResult {
        ensureInitialized()
        val msg = dao.getMessageById(messageId)
            ?: return ActionResult.Error("Message not found")
        deleteLocalFileIfOwned(msg.attachmentLocalPath)
        dao.deleteMessageById(messageId)

        val remaining = dao.getMessagesForConversation(msg.conversationId)
        val last = remaining.lastOrNull { it.entryType == "message" }
        val preview = when {
            last == null -> "No messages yet"
            !last.body.isNullOrBlank() -> last.body
            !last.attachmentName.isNullOrBlank() -> "Shared ${last.attachmentName}"
            else -> "No messages yet"
        }
        dao.updateConversationPreview(
            conversationId = msg.conversationId,
            preview = preview,
            displayTime = last?.displayTime.orEmpty(),
            lastActivityAt = last?.createdAt ?: System.currentTimeMillis(),
            unread = false
        )
        return ActionResult.Success("Message deleted")
    }

    suspend fun deleteAnnouncement(id: Long): ActionResult {
        ensureInitialized()
        val ann = dao.getAnnouncementById(id)
            ?: return ActionResult.Error("Announcement not found")
        deletedRemoteIds.add(ann.remoteId)
        dao.deleteAnnouncementById(id)
        recordActivity("Announcement deleted", "Deleted \"${ann.title}\"")
        return ActionResult.Success("Deleted announcement")
    }

    suspend fun deleteNote(id: Long): ActionResult {
        ensureInitialized()
        val note = dao.getNoteById(id)
            ?: return ActionResult.Error("Note not found")
        deletedRemoteIds.add(note.remoteId)
        noteRecoveryJobs.remove(note.remoteId)?.cancel()
        incomingBuffers.remove(note.remoteId)
        noteSenderByRemoteId.remove(note.remoteId)
        clearNoteProgress(note.remoteId)
        deleteLocalFileIfOwned(note.localFilePath)
        dao.deleteNoteById(id)
        recordActivity("Note deleted", "Deleted \"${note.title}\"")
        return ActionResult.Success("Deleted note \"${note.title}\"")
    }

    suspend fun deleteFileTransfer(transferId: String): ActionResult {
        ensureInitialized()
        val transfer = dao.getTransferById(transferId)
            ?: return ActionResult.Error("Transfer not found")
        outgoingFiles.remove(transferId)
        incomingBuffers.remove(transferId)
        deleteLocalFileIfOwned(transfer.localFilePath)
        dao.deleteTransferById(transferId)
        recordActivity("File transfer deleted", "Removed transfer with ${transfer.peerName}")
        return ActionResult.Success("Deleted shared file entry")
    }

    private fun deleteLocalFileIfOwned(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            val ownedDir = File(context.filesDir, "bitchat_files").canonicalPath
            if (file.exists() && file.canonicalPath.startsWith(ownedDir)) {
                file.delete()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Offline Bluetooth LE Voice Calling (E2E Encrypted)
    // -------------------------------------------------------------------------

    suspend fun startVoiceCall(peerHexId: String): ActionResult {
        ensureInitialized()
        val self = dao.getSelfUser() ?: return ActionResult.Error("Complete your profile setup first")
        if (!session.isRunning()) {
            return ActionResult.Error("Turn on Bluetooth and start the BLE Mesh first")
        }
        if (session.readyPeers().isEmpty()) {
            return ActionResult.Error("No nearby Bluetooth LE peers connected")
        }
        if (voiceCallManager.isBusy()) {
            return ActionResult.Error("A call is already in progress")
        }

        val normalized = peerHexId.lowercase(Locale.ROOT)
        val targetPeer = runCatching { PeerId(normalized) }.getOrNull()
            ?: return ActionResult.Error("Peer ID unavailable")
        val peer = dao.getPeerByHexId(normalized)
        val peerName = peer?.fullName ?: "Peer ${normalized.take(6).uppercase(Locale.ROOT)}"
        val peerInitials = peer?.initials ?: normalized.take(2).uppercase(Locale.ROOT)
        val peerColor = peer?.avatarColor ?: avatarColorForPeer(normalized)

        val callId = "call-${UUID.randomUUID().toString().take(8)}"
        val offer = MeshAppPayload.CallSignal(
            callId = callId,
            action = "offer",
            callerName = self.fullName,
            callerInitials = self.initials,
            callerColor = self.avatarColor,
            sentAtEpochMs = System.currentTimeMillis()
        )
        when (val wrapped = wrapForDirectPeer(targetPeer, offer)) {
            is E2eeWrapResult.Encrypted -> {
                session.sendMessage(targetPeer, wrapped.wireBytes)
                    ?: return ActionResult.Error("BLE mesh is not running")
                voiceCallManager.startOutgoingCall(
                    callId = callId,
                    peerHexId = normalized,
                    peerName = peerName,
                    peerInitials = peerInitials,
                    peerColor = peerColor
                )
                recordActivity("Bluetooth call started", "Calling $peerName (E2EE)")
                return ActionResult.Success("Calling $peerName over Bluetooth…")
            }

            E2eeWrapResult.MissingRecipientKey -> {
                sendOwnProfileTo(targetPeer)
                return ActionResult.Error("Syncing $peerName's encryption key — tap Call again in a moment")
            }

            is E2eeWrapResult.Failed -> {
                return ActionResult.Error("Could not start encrypted call: ${wrapped.reason}")
            }
        }
    }

    suspend fun acceptIncomingCall(): ActionResult {
        val incoming = voiceCallManager.callState.value as? VoiceCallState.IncomingRinging
            ?: return ActionResult.Error("No incoming call to accept")
        val self = dao.getSelfUser() ?: return ActionResult.Error("Profile not ready")
        val targetPeer = runCatching { PeerId(incoming.peerHexId) }.getOrNull()
            ?: return ActionResult.Error("Caller peer ID unavailable")
        val remotePubKey = dao.getPeerByHexId(incoming.peerHexId)?.publicKeyBase64
            ?: return ActionResult.Error("Caller encryption key unavailable")

        val acceptSignal = MeshAppPayload.CallSignal(
            callId = incoming.callId,
            action = "accept",
            callerName = self.fullName,
            callerInitials = self.initials,
            callerColor = self.avatarColor,
            sentAtEpochMs = System.currentTimeMillis()
        )
        when (val wrapped = wrapForDirectPeer(targetPeer, acceptSignal)) {
            is E2eeWrapResult.Encrypted -> {
                session.sendMessage(targetPeer, wrapped.wireBytes)
            }
            else -> return ActionResult.Error("Could not send encrypted call acceptance")
        }

        val localPeer = session.getOrCreateLocalPeerId()
        val myKeys = keyPairStore.getOrCreateKeyPair()
        voiceCallManager.startActiveCall(
            callId = incoming.callId,
            peerHexId = incoming.peerHexId,
            peerName = incoming.peerName,
            peerInitials = incoming.peerInitials,
            peerColor = incoming.peerColor,
            hopsUsed = incoming.hopsUsed,
            credentials = ActiveAudioCredentials(
                localPeerHex = localPeer.value,
                remotePeerId = targetPeer,
                myPrivateKeyBase64 = myKeys.privateKeyBase64,
                remotePublicKeyBase64 = remotePubKey
            )
        )
        recordActivity("Bluetooth call active", "Connected with ${incoming.peerName} (E2EE)")
        return ActionResult.Success("Connected with ${incoming.peerName}")
    }

    suspend fun declineIncomingCall() {
        val prev = voiceCallManager.endCall()
        if (prev is VoiceCallState.IncomingRinging) {
            sendCallSignal(prev.peerHexId, prev.callId, "decline")
            logCallEventInChat(prev.peerHexId, "Declined Bluetooth voice call")
            recordActivity("Call declined", "Declined call from ${prev.peerName}")
        }
    }

    suspend fun endActiveCall() {
        val prev = voiceCallManager.endCall()
        when (prev) {
            is VoiceCallState.OutgoingRinging -> {
                sendCallSignal(prev.peerHexId, prev.callId, "end")
                logCallEventInChat(prev.peerHexId, "Cancelled Bluetooth voice call")
                recordActivity("Call cancelled", "Ended call to ${prev.peerName}")
            }
            is VoiceCallState.Active -> {
                sendCallSignal(prev.peerHexId, prev.callId, "end")
                val durationLabel = formatDurationLabel(System.currentTimeMillis() - prev.startedAtEpochMs)
                logCallEventInChat(prev.peerHexId, "Bluetooth voice call · $durationLabel")
                recordActivity("Call ended", "${prev.peerName} ($durationLabel)")
            }
            is VoiceCallState.IncomingRinging -> {
                sendCallSignal(prev.peerHexId, prev.callId, "decline")
                logCallEventInChat(prev.peerHexId, "Declined Bluetooth voice call")
            }
            VoiceCallState.Idle -> Unit
        }
    }

    fun toggleCallMute() = voiceCallManager.toggleMute()
    fun toggleCallSpeaker() = voiceCallManager.toggleSpeaker()
    fun toggleCallPttMode() = voiceCallManager.togglePttMode()
    fun setCallPttPressed(pressed: Boolean) = voiceCallManager.setPttPressed(pressed)

    private suspend fun sendCallSignal(peerHexId: String, callId: String, action: String) {
        if (!session.isRunning()) return
        val self = dao.getSelfUser() ?: return
        val targetPeer = runCatching { PeerId(peerHexId) }.getOrNull() ?: return
        val signal = MeshAppPayload.CallSignal(
            callId = callId,
            action = action,
            callerName = self.fullName,
            callerInitials = self.initials,
            callerColor = self.avatarColor,
            sentAtEpochMs = System.currentTimeMillis()
        )
        val wrapped = wrapForDirectPeer(targetPeer, signal)
        if (wrapped is E2eeWrapResult.Encrypted) {
            session.sendMessage(targetPeer, wrapped.wireBytes)
        }
    }

    private suspend fun handleCallTimeout(callId: String, peerHexId: String, wasIncoming: Boolean) {
        if (!wasIncoming) {
            sendCallSignal(peerHexId, callId, "end")
            logCallEventInChat(peerHexId, "No answer on Bluetooth voice call")
        } else {
            logCallEventInChat(peerHexId, "Missed Bluetooth voice call")
        }
        recordActivity("Call timed out", "Unanswered call (${peerHexId.take(8)}…)")
    }

    private suspend fun logCallEventInChat(peerHexId: String, label: String) {
        val convId = startOrOpenPeerConversation(peerHexId)
        val now = System.currentTimeMillis()
        dao.insertMessage(
            MessageEntity(
                conversationId = convId,
                entryType = "relay_notice",
                relayLabel = label,
                createdAt = now
            )
        )
        dao.updateConversationPreview(
            conversationId = convId,
            preview = label,
            displayTime = formatShortTime(now),
            lastActivityAt = now,
            unread = false
        )
    }

    private fun formatDurationLabel(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(1L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun inspectUri(uri: Uri): PickedLocalFile {
        var name = "shared_file"
        var size = 0L
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        return PickedLocalFile(uri = uri, name = name, mimeType = mime, sizeBytes = size)
    }

    fun openLocalFile(localFilePath: String?, mimeType: String?): ActionResult {
        if (localFilePath.isNullOrBlank()) {
            return ActionResult.Error("No local file attached to open")
        }
        val file = File(localFilePath)
        if (!file.exists()) {
            return ActionResult.Error("File not found on device storage")
        }
        return try {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val resolvedMime = inferMimeType(file.name, mimeType)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ActionResult.Success("Opening ${file.name}")
        } catch (_: Exception) {
            ActionResult.Error("No app installed to open ${file.name}")
        }
    }

    // -------------------------------------------------------------------------
    // Inbound BLE Mesh Collectors + Store-and-Forward Flush
    // -------------------------------------------------------------------------

    private fun observeMeshLifecycle() {
        scope.launch {
            session.state.collect { state ->
                when (state) {
                    is MeshSessionState.Running -> {
                        ensureInitialized()
                        recordActivity("Mesh started", "Local ID: ${state.localPeerId.value.take(12)}…")
                        if (state.readyPeers.isNotEmpty()) {
                            broadcastOwnProfile()
                        }
                    }
                    MeshSessionState.Stopped -> {
                        voiceCallManager.endCall()
                        dao.clearAllBleConnectedFlags()
                        recordActivity("Mesh stopped", "BLE advertising & scanning paused")
                    }
                    is MeshSessionState.Failed -> {
                        voiceCallManager.endCall()
                        dao.clearAllBleConnectedFlags()
                        recordActivity("Mesh error", state.reason)
                    }
                    MeshSessionState.Starting -> Unit
                }
            }
        }
    }

    private fun observeLinkEvents() {
        scope.launch {
            session.linkEvents.collect { event ->
                ensureInitialized()
                when (event) {
                    is LinkEvent.Connected -> {
                        val hex = event.peerId.value
                        val existing = dao.getPeerByHexId(hex)
                        if (existing != null) {
                            dao.updatePeerConnectivity(
                                peerHexId = hex,
                                connected = true,
                                nearby = true,
                                statusLabel = "BLE Connected",
                                signalBars = 5,
                                lastSeenAt = System.currentTimeMillis()
                            )
                        } else {
                            val shortTag = hex.take(6).uppercase(Locale.ROOT)
                            dao.upsertPeer(
                                PeerEntity(
                                    id = "peer-$hex",
                                    peerHexId = hex,
                                    fullName = "Peer $shortTag",
                                    initials = shortTag.take(2),
                                    avatarColor = avatarColorForPeer(hex),
                                    roleLabel = "Nearby BLE Device",
                                    campus = "JSSATE Bengaluru",
                                    statusLabel = "BLE Connected",
                                    isSelf = false,
                                    isNearby = true,
                                    isBleConnected = true,
                                    signalBars = 5,
                                    lastSeenAt = System.currentTimeMillis()
                                )
                            )
                        }
                        val convId = startOrOpenPeerConversation(hex)
                        recordActivity("Peer connected", "BLE handshake ready with ${hex.take(8)}…")
                        // Give the remote peer a moment to register the READY link and subscribe
                        // to notifications, then send our Profile reliably (with ACK/retry) plus
                        // a multi-hop broadcast so distant peers also learn our name & public key.
                        scope.launch {
                            delay(600L)
                            sendOwnProfileTo(event.peerId, isReply = false)
                            delay(250L)
                            broadcastOwnProfile()
                            delay(300L)
                            flushQueuedMessages(convId, event.peerId)
                            flushQueuedMessages(BitChatInitialData.CAMPUS_BROADCAST_ID, null)
                            syncCustomGroupsForPeer(hex)
                            delay(400L)
                            syncRecentBroadcastsForPeer(hex)
                        }
                    }

                    is LinkEvent.Disconnected -> {
                        val hex = event.peerId.value
                        syncedRemoteIdsByPeer.remove(hex)
                        dao.updatePeerConnectivity(
                            peerHexId = hex,
                            connected = false,
                            nearby = false,
                            statusLabel = "Offline",
                            signalBars = 0,
                            lastSeenAt = System.currentTimeMillis()
                        )
                        recordActivity("Peer disconnected", "${hex.take(8)}… (${event.reason ?: "link closed"})")
                    }

                    is LinkEvent.Failed -> {
                        recordActivity("BLE link notice", event.reason)
                    }
                }
            }
        }
    }

    private suspend fun flushQueuedMessages(conversationId: String, targetPeer: PeerId?) {
        if (!session.isRunning()) return
        val self = dao.getSelfUser() ?: return
        val conv = dao.getConversationById(conversationId) ?: return
        val queued = dao.getQueuedOutgoingMessages(conversationId)
        if (queued.isEmpty()) return

        var flushedCount = 0
        for (msg in queued) {
            val attachmentFile = msg.attachmentLocalPath?.let { File(it) }?.takeIf { it.exists() && it.isFile }
            val attachmentBytes = attachmentFile?.let { file ->
                withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
            }?.takeIf { it.size <= MAX_BLE_FILE_BYTES }
            val attachmentTransferId = if (attachmentBytes != null && msg.attachmentName != null) {
                "att-${UUID.randomUUID().toString().take(8)}"
            } else {
                null
            }
            val attachmentTotalChunks = if (attachmentBytes != null) {
                computeChunkCount(attachmentBytes.size)
            } else {
                0
            }

            val isPrivateGroup = isCustomPrivateGroup(conv)
            val clientMsgId = if (isPrivateGroup) {
                msg.packetId ?: "gmsg-${UUID.randomUUID().toString().take(12)}"
            } else {
                null
            }
            val payload = MeshAppPayload.Chat(
                conversationId = if (conv.isGroup) conv.id else (self.peerHexId ?: "me"),
                isGroup = conv.isGroup,
                groupTitle = if (conv.isGroup) conv.title else null,
                senderName = self.fullName,
                senderInitials = self.initials,
                senderColor = self.avatarColor,
                text = msg.body.orEmpty(),
                attachmentName = msg.attachmentName,
                attachmentBadge = msg.attachmentBadge,
                attachmentSizeLabel = msg.attachmentSizeLabel,
                sentAtEpochMs = msg.createdAt,
                attachmentTransferId = attachmentTransferId,
                attachmentMimeType = attachmentFile?.let { inferMimeType(it.name, null) },
                attachmentTotalChunks = attachmentTotalChunks,
                clientMessageId = clientMsgId
            )
            if (isPrivateGroup) {
                val res = sendE2eeGroupChatPayload(
                    conv = conv,
                    payload = payload,
                    attachmentTransferId = attachmentTransferId,
                    attachmentBytes = attachmentBytes,
                    existingMessageId = msg.id
                )
                if (res.sentKeys.isNotEmpty()) {
                    val status = if (res.sentKeys.any { earlyAcks.remove(it) }) "delivered" else "relayed"
                    dao.updateMessagePacketAndStatus(msg.id, clientMsgId ?: res.sentKeys.first(), status)
                    flushedCount++
                }
                continue
            }
            val directTarget: PeerId?
            val msgKey = if (conv.isGroup || targetPeer == null) {
                directTarget = null
                session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            } else {
                directTarget = targetPeer
                when (val wrapped = wrapForDirectPeer(targetPeer, payload)) {
                    is E2eeWrapResult.Encrypted -> session.sendMessage(targetPeer, wrapped.wireBytes)
                    E2eeWrapResult.MissingRecipientKey -> {
                        // Keep queued until peer's public key arrives — never leak plaintext
                        sendOwnProfileTo(targetPeer, isReply = false)
                        break
                    }
                    is E2eeWrapResult.Failed -> continue
                }
            }
            if (msgKey != null) {
                dao.updateMessagePacketAndStatus(msg.id, msgKey.toString(), "relayed")
                flushedCount++
                if (attachmentTransferId != null && attachmentBytes != null) {
                    scope.launch {
                        streamFileChunks(
                            transferId = attachmentTransferId,
                            bytes = attachmentBytes,
                            destination = directTarget
                        )
                    }
                }
            }
        }
        if (flushedCount > 0) {
            recordActivity("Outbox flushed", "Sent $flushedCount queued message(s) to ${conv.title}")
        }
    }

    private fun observeMeshEvents() {
        scope.launch {
            session.meshEvents.collect { event ->
                ensureInitialized()
                when (event) {
                    is MeshEvent.MessageDelivered -> handleDeliveredPacket(event)

                    is MeshEvent.EndToEndAckReceived -> {
                        val ackHex = event.messageId.toString()
                        earlyAcks.add(ackHex)
                        dao.updateMessageDeliveryStatus(ackHex, "delivered")
                        groupPacketToMessageId.remove(ackHex)?.let { mappedId ->
                            dao.updateMessageDeliveryStatusById(mappedId, "delivered")
                        }
                        recordActivity("End-to-end ACK", "Confirmed by ${event.acknowledgedBy.value.take(8)}…")
                    }

                    is MeshEvent.MessageDeliveryFailed -> {
                        dao.updateMessageDeliveryStatus(event.messageId.toString(), "failed")
                        recordActivity("Delivery failed", "No ACK from ${event.destination.value.take(8)}…")
                    }

                    is MeshEvent.PacketRelayed -> {
                        recordActivity("Packet relayed", "Forwarded ${event.packetType} to ${event.forwardedTo.size} peer(s)")
                    }

                    is MeshEvent.TtlExpired -> {
                        recordActivity("TTL expired", "Dropped packet ${event.packetId.toString().take(8)}…")
                    }

                    is MeshEvent.PacketRejected -> {
                        recordActivity("Packet rejected", event.reason)
                    }

                    is MeshEvent.LinkSendFailed -> {
                        recordActivity(
                            "BLE write failed",
                            "${event.targetPeer.value.take(8)}…: ${event.reason}"
                        )
                    }

                    is MeshEvent.DuplicateDropped,
                    is MeshEvent.ForwardingQueueFull -> Unit
                }
            }
        }
    }

    private suspend fun handleDeliveredPacket(event: MeshEvent.MessageDelivered) {
        val sourceHex = event.source.value
        val msgKeyHex = event.messageId.toString()
        val hopsUsed = (ProtocolLimits.INITIAL_TTL - event.packet.ttl).coerceAtLeast(0)

        // Hot path: compact binary E2EE real-time voice audio frames (no JSON overhead)
        if (VoiceFrameCodec.isVoiceFrame(event.packet.payload)) {
            voiceCallManager.onIncomingVoiceFrame(sourceHex, event.packet.payload)
            return
        }

        when (val decoded = MeshAppPayloadCodec.decode(event.packet.payload)) {
            is MeshAppPayload.EncryptedEnvelope -> {
                val localPeer = session.getOrCreateLocalPeerId()
                val myKeys = keyPairStore.getOrCreateKeyPair()
                val plaintextBytes = try {
                    MeshE2eeCrypto.decrypt(
                        myPrivateKeyBase64 = myKeys.privateKeyBase64,
                        senderPublicKeyBase64 = decoded.senderPublicKeyBase64,
                        senderPeerHex = sourceHex,
                        recipientPeerHex = localPeer.value,
                        ivBase64 = decoded.ivBase64,
                        ciphertextBase64 = decoded.ciphertextBase64
                    )
                } catch (_: Exception) {
                    recordActivity("E2EE decrypt rejected", "Resyncing keys with ${sourceHex.take(8)}…")
                    runCatching { PeerId(sourceHex) }.getOrNull()?.let { sendOwnProfileTo(it) }
                    return
                }
                // Remember sender's public key for encrypted replies (even if peer row is new)
                val existingPeer = dao.getPeerByHexId(sourceHex)
                if (existingPeer != null) {
                    if (existingPeer.publicKeyBase64 != decoded.senderPublicKeyBase64) {
                        dao.upsertPeer(existingPeer.copy(publicKeyBase64 = decoded.senderPublicKeyBase64))
                    }
                } else {
                    val shortTag = sourceHex.take(6).uppercase(Locale.ROOT)
                    dao.upsertPeer(
                        PeerEntity(
                            id = "peer-$sourceHex",
                            peerHexId = sourceHex,
                            fullName = "Peer $shortTag",
                            initials = shortTag.take(2),
                            avatarColor = avatarColorForPeer(sourceHex),
                            roleLabel = if (hopsUsed == 0) "Nearby BLE Device" else "Mesh peer · $hopsUsed hop(s) away",
                            campus = "JSSATE Bengaluru",
                            statusLabel = if (hopsUsed == 0) "BLE Connected" else "Mesh peer · $hopsUsed hop(s) away",
                            isSelf = false,
                            isNearby = true,
                            isBleConnected = true,
                            signalBars = (5 - hopsUsed).coerceAtLeast(2),
                            publicKeyBase64 = decoded.senderPublicKeyBase64,
                            lastSeenAt = System.currentTimeMillis()
                        )
                    )
                }
                val inner = MeshAppPayloadCodec.decode(plaintextBytes) ?: return
                dispatchDecodedPayload(sourceHex, msgKeyHex, hopsUsed, inner)
            }
            else -> dispatchDecodedPayload(sourceHex, msgKeyHex, hopsUsed, decoded, event.packet.payload)
        }
    }

    private suspend fun dispatchDecodedPayload(
        sourceHex: String,
        msgKeyHex: String,
        hopsUsed: Int,
        decoded: MeshAppPayload?,
        rawPayload: ByteArray = ByteArray(0)
    ) {
        when (decoded) {
            is MeshAppPayload.Profile -> handleInboundProfile(sourceHex, hopsUsed, decoded)
            is MeshAppPayload.Chat -> handleInboundChat(sourceHex, msgKeyHex, hopsUsed, decoded)
            is MeshAppPayload.GroupSync -> handleInboundGroupSync(sourceHex, hopsUsed, decoded)
            is MeshAppPayload.Announcement -> handleInboundAnnouncement(decoded)
            is MeshAppPayload.SharedNote -> handleInboundNote(sourceHex, decoded)
            is MeshAppPayload.FileOffer -> handleInboundFileOffer(sourceHex, decoded)
            is MeshAppPayload.FileResponse -> handleInboundFileResponse(decoded)
            is MeshAppPayload.FileChunk -> handleInboundFileChunk(decoded)
            is MeshAppPayload.FileChunkRequest -> handleInboundFileChunkRequest(sourceHex, decoded)
            is MeshAppPayload.CallSignal -> handleInboundCallSignal(sourceHex, hopsUsed, decoded)
            is MeshAppPayload.EncryptedEnvelope -> Unit
            null -> {
                val rawText = rawPayload.toString(Charsets.UTF_8).trim()
                if (rawText.isNotEmpty()) {
                    val fallback = MeshAppPayload.Chat(
                        conversationId = sourceHex,
                        isGroup = false,
                        senderName = dao.getPeerByHexId(sourceHex)?.fullName
                            ?: "Peer ${sourceHex.take(6).uppercase(Locale.ROOT)}",
                        senderInitials = sourceHex.take(2).uppercase(Locale.ROOT),
                        senderColor = avatarColorForPeer(sourceHex),
                        text = rawText,
                        sentAtEpochMs = System.currentTimeMillis()
                    )
                    handleInboundChat(sourceHex, msgKeyHex, hopsUsed, fallback)
                }
            }
        }
    }

    private suspend fun handleInboundProfile(
        sourceHex: String,
        hopsUsed: Int,
        profile: MeshAppPayload.Profile
    ) {
        val existing = dao.getPeerByHexId(sourceHex)
        val peerId = existing?.id ?: "peer-$sourceHex"
        val isDirect = hopsUsed == 0
        val statusText = if (isDirect) {
            "BLE Connected"
        } else {
            "Mesh peer · $hopsUsed hop${if (hopsUsed == 1) "" else "s"} away"
        }
        val relayText = if (isDirect) {
            "Direct BLE link · End-to-end encrypted"
        } else {
            "Multi-hop ($hopsUsed relay hop${if (hopsUsed == 1) "" else "s"}) · End-to-end encrypted"
        }
        dao.upsertPeer(
            PeerEntity(
                id = peerId,
                peerHexId = sourceHex,
                fullName = profile.fullName,
                initials = profile.initials,
                avatarColor = profile.avatarColor,
                roleLabel = profile.roleLabel,
                campus = profile.campus,
                statusLabel = statusText,
                isSelf = false,
                isNearby = true,
                isBleConnected = true,
                signalBars = if (isDirect) 5 else (5 - hopsUsed).coerceAtLeast(2),
                publicKeyBase64 = profile.publicKeyBase64 ?: existing?.publicKeyBase64,
                lastSeenAt = System.currentTimeMillis()
            )
        )
        val convId = startOrOpenPeerConversation(sourceHex)
        val existingConv = dao.getConversationById(convId)
        if (existingConv != null) {
            dao.upsertConversation(
                existingConv.copy(
                    title = profile.fullName,
                    initials = profile.initials,
                    avatarColor = profile.avatarColor,
                    roleLabel = profile.roleLabel,
                    statusLabel = statusText,
                    relaySummary = relayText
                )
            )
        }
        recordActivity("Peer profile synced", "${profile.fullName} ($statusText)")

        // Two-way multi-hop discovery: when we learn about a peer (direct or multi-hop)
        // from an initial profile announcement, reply directly with our own profile +
        // public key (marked isReply = true so there is never a reply loop).
        val localPeer = session.getOrCreateLocalPeerId()
        runCatching { PeerId(sourceHex) }.getOrNull()?.let { targetPeer ->
            if (!profile.isReply && sourceHex != localPeer.value) {
                val now = System.currentTimeMillis()
                val lastReply = lastProfileReplyAt[sourceHex] ?: 0L
                if (now - lastReply >= PROFILE_REPLY_COOLDOWN_MS) {
                    lastProfileReplyAt[sourceHex] = now
                    scope.launch {
                        sendOwnProfileTo(targetPeer, isReply = true)
                        syncRecentBroadcastsForPeer(sourceHex)
                    }
                }
            }
            flushQueuedMessages(convId, targetPeer)
            syncCustomGroupsForPeer(sourceHex)
        }
    }

    private suspend fun handleInboundGroupSync(
        sourceHex: String,
        hopsUsed: Int,
        sync: MeshAppPayload.GroupSync
    ) {
        val localPeer = session.getOrCreateLocalPeerId()
        val incomingMembers = sync.members.map {
            GroupMemberItem(
                peerHexId = it.peerHexId.lowercase(Locale.ROOT),
                fullName = it.fullName,
                initials = it.initials,
                avatarColor = it.avatarColor
            )
        }
        // Only accept private groups that include us
        if (incomingMembers.none { it.peerHexId == localPeer.value }) return

        val existing = dao.getConversationById(sync.groupId)
        val encodedMembers = encodeGroupMembers(incomingMembers)
        val roleText = formatGroupMemberNames(incomingMembers)
        val actor = sync.actorName.ifBlank {
            dao.getPeerByHexId(sourceHex)?.fullName ?: "A classmate"
        }

        val defaultPreview = when (sync.action) {
            "rename" -> "$actor renamed the group to \"${sync.title}\""
            "leave" -> "$actor left the group"
            "update" -> "$actor updated group members"
            else -> "$actor created this group"
        }

        dao.upsertConversation(
            ConversationEntity(
                id = sync.groupId,
                peerHexId = null,
                title = sync.title,
                initials = computeInitials(sync.title),
                avatarColor = sync.avatarColor.ifBlank { existing?.avatarColor ?: avatarColorForPeer(sync.groupId) },
                roleLabel = roleText,
                statusLabel = groupStatusLabel(incomingMembers.size),
                isGroup = true,
                memberCount = incomingMembers.size,
                unread = existing == null || existing.unread,
                lastMessagePreview = existing?.lastMessagePreview?.takeIf { it.isNotBlank() } ?: defaultPreview,
                displayTime = existing?.displayTime?.takeIf { it.isNotBlank() } ?: formatShortTime(sync.updatedAtEpochMs),
                relaySummary = groupRelaySummary(incomingMembers.size),
                relayHopsJson = json.encodeToString(
                    incomingMembers.map { RelayHopItem(it.fullName, it.initials, isRelay = false) }
                ),
                memberListJson = encodedMembers,
                lastActivityAt = max(existing?.lastActivityAt ?: 0L, sync.updatedAtEpochMs)
            )
        )

        val noticeLabel = when {
            existing == null -> "$actor added you to \"${sync.title}\" (${incomingMembers.size} members · E2EE)"
            sync.action == "rename" && existing.title != sync.title -> "$actor renamed the group to \"${sync.title}\""
            sync.action == "leave" && existing.memberListJson != encodedMembers -> "$actor left the group"
            sync.action == "update" && existing.memberListJson != encodedMembers ->
                "$actor updated group members (${incomingMembers.size} members)"
            else -> null
        }

        if (noticeLabel != null) {
            dao.insertMessage(
                MessageEntity(
                    conversationId = sync.groupId,
                    entryType = "relay_notice",
                    relayLabel = noticeLabel,
                    createdAt = sync.updatedAtEpochMs
                )
            )
            recordActivity("Group synced", "\"${sync.title}\" ($hopsUsed hop(s))")
            if (existing == null && (!session.isAppInForeground() || activeViewingConversationId != sync.groupId)) {
                notificationHelper.notifyIncomingMessage(
                    conversationId = sync.groupId,
                    title = sync.title,
                    body = "$actor added you to \"${sync.title}\""
                )
            }
        }
    }

    private suspend fun handleInboundChat(
        sourceHex: String,
        msgKeyHex: String,
        hopsUsed: Int,
        chat: MeshAppPayload.Chat
    ) {
        val dedupeKey = chat.clientMessageId ?: msgKeyHex
        if (dao.getMessageByPacketId(dedupeKey) != null) return

        val convId = if (chat.isGroup) {
            val existingGroup = dao.getConversationById(chat.conversationId)
            if (existingGroup == null) {
                val isPrivate = chat.conversationId != BitChatInitialData.CAMPUS_BROADCAST_ID
                dao.upsertConversation(
                    ConversationEntity(
                        id = chat.conversationId,
                        title = chat.groupTitle ?: if (isPrivate) "Private Group" else "Campus Broadcast",
                        initials = computeInitials(chat.groupTitle ?: "GP"),
                        avatarColor = if (isPrivate) avatarColorForPeer(chat.conversationId) else "avatar-study",
                        roleLabel = if (isPrivate) "Private E2EE group" else "Group · BLE Mesh Broadcast",
                        statusLabel = if (isPrivate) "E2EE BLE group" else "Multi-hop broadcast channel",
                        isGroup = true,
                        memberCount = 2,
                        unread = true,
                        lastMessagePreview = chat.text,
                        displayTime = formatShortTime(chat.sentAtEpochMs),
                        relaySummary = if (isPrivate) "Private E2EE group · $hopsUsed relay hop(s)" else "Group mesh broadcast · $hopsUsed relay hop(s)",
                        lastActivityAt = chat.sentAtEpochMs
                    )
                )
            }
            chat.conversationId
        } else {
            val id = startOrOpenPeerConversation(sourceHex)
            val conv = dao.getConversationById(id)
            if (conv != null && conv.title.startsWith("Peer ")) {
                dao.upsertConversation(
                    conv.copy(
                        title = chat.senderName,
                        initials = chat.senderInitials,
                        avatarColor = chat.senderColor
                    )
                )
            }
            id
        }

        if (hopsUsed > 0) {
            dao.insertMessage(
                MessageEntity(
                    conversationId = convId,
                    entryType = "relay_notice",
                    relayLabel = "Message relayed over $hopsUsed BLE mesh hop${if (hopsUsed == 1) "" else "s"}",
                    createdAt = chat.sentAtEpochMs - 1
                )
            )
        }

        val hasIncomingAttachmentChunks =
            !chat.attachmentTransferId.isNullOrBlank() && chat.attachmentTotalChunks > 0
        val initialSizeLabel = if (hasIncomingAttachmentChunks) {
            "Receiving over BLE…"
        } else {
            chat.attachmentSizeLabel
        }

        val insertedMsgId = dao.insertMessage(
            MessageEntity(
                packetId = dedupeKey,
                conversationId = convId,
                senderId = sourceHex,
                senderName = chat.senderName,
                entryType = "message",
                body = chat.text.ifEmpty { null },
                hasAttachment = chat.attachmentName != null,
                attachmentName = chat.attachmentName,
                attachmentBadge = chat.attachmentBadge,
                attachmentSizeLabel = initialSizeLabel,
                deliveryStatus = "delivered",
                displayTime = formatShortTime(chat.sentAtEpochMs),
                createdAt = chat.sentAtEpochMs
            )
        )

        if (hasIncomingAttachmentChunks && chat.attachmentTransferId != null) {
            registerIncomingTarget(
                transferId = chat.attachmentTransferId,
                fileName = chat.attachmentName ?: "attachment.bin",
                totalChunks = chat.attachmentTotalChunks,
                target = IncomingChunkTarget.ChatAttachment(
                    messageId = insertedMsgId,
                    sizeBytes = 0L
                )
            )
        }

        val preview = if (chat.isGroup) "${chat.senderName}: ${chat.text}" else chat.text
        val resolvedPreview = preview.ifEmpty { "Shared ${chat.attachmentName ?: "file"}" }
        val isViewingThisChat = session.isAppInForeground() && activeViewingConversationId == convId
        dao.updateConversationPreview(
            conversationId = convId,
            preview = resolvedPreview,
            displayTime = formatShortTime(chat.sentAtEpochMs),
            lastActivityAt = chat.sentAtEpochMs,
            unread = !isViewingThisChat
        )
        recordActivity("Message received", "From ${chat.senderName} ($hopsUsed hop(s))")
        if (!isViewingThisChat) {
            val convTitle = if (chat.isGroup) {
                dao.getConversationById(convId)?.title ?: chat.groupTitle ?: "Group chat"
            } else {
                chat.senderName
            }
            val notifBody = when {
                chat.text.isNotBlank() && chat.isGroup -> "${chat.senderName}: ${chat.text}"
                chat.text.isNotBlank() -> chat.text
                chat.isGroup -> "${chat.senderName} sent ${chat.attachmentName ?: "a file"}"
                else -> "Sent ${chat.attachmentName ?: "a file"}"
            }
            notificationHelper.notifyIncomingMessage(
                conversationId = convId,
                title = convTitle,
                body = notifBody
            )
        }
    }

    private suspend fun handleInboundAnnouncement(ann: MeshAppPayload.Announcement) {
        if (ann.remoteId in deletedRemoteIds) return
        if (dao.getAnnouncementByRemoteId(ann.remoteId) != null) return
        dao.insertAnnouncement(
            AnnouncementEntity(
                remoteId = ann.remoteId,
                tag = ann.tag,
                title = ann.title,
                body = ann.body,
                authorName = ann.authorName,
                authorInitials = ann.authorInitials,
                authorColor = ann.authorColor,
                featured = false,
                displayDate = formatShortTime(ann.createdAtEpochMs),
                createdAt = ann.createdAtEpochMs
            )
        )
        recordActivity("Announcement received", "\"${ann.title}\" by ${ann.authorName}")
        notificationHelper.notifyIncomingAnnouncement(
            remoteId = ann.remoteId,
            tag = ann.tag,
            title = ann.title,
            authorName = ann.authorName,
            body = ann.body
        )
    }

    private suspend fun handleInboundNote(sourceHex: String, note: MeshAppPayload.SharedNote) {
        if (note.remoteId in deletedRemoteIds) return
        noteSenderByRemoteId[note.remoteId] = sourceHex
        val expectsFile = note.totalChunks > 0 && !note.fileName.isNullOrBlank()
        val existing = dao.getNoteByRemoteId(note.remoteId)
        if (existing != null) {
            // If we previously only received metadata without the file, allow late-arriving chunks
            if (expectsFile && existing.localFilePath.isNullOrBlank()) {
                registerIncomingTarget(
                    transferId = note.remoteId,
                    fileName = note.fileName ?: "study_note",
                    totalChunks = note.totalChunks,
                    target = IncomingChunkTarget.SharedNoteFile(note.remoteId)
                )
                val activeBuf = incomingBuffers[note.remoteId]
                if (activeBuf != null && !activeBuf.finalized.get() && activeBuf.chunks.size < note.totalChunks) {
                    updateNoteProgress(note.remoteId, activeBuf.chunks.size, note.totalChunks)
                    scheduleNoteRecoveryWatchdog(note.remoteId)
                }
            }
            return
        }
        dao.insertNote(
            SharedNoteEntity(
                remoteId = note.remoteId,
                category = note.category,
                title = note.title,
                description = note.description,
                noteType = note.noteType,
                authorName = note.authorName,
                authorInitials = note.authorInitials,
                authorColor = note.authorColor,
                fileName = note.fileName,
                mimeType = note.mimeType,
                sizeBytes = note.sizeBytes,
                sizeLabel = note.sizeLabel,
                availableOffline = !expectsFile,
                displayDate = formatShortTime(note.createdAtEpochMs),
                createdAt = note.createdAtEpochMs
            )
        )
        if (expectsFile) {
            registerIncomingTarget(
                transferId = note.remoteId,
                fileName = note.fileName ?: "study_note",
                totalChunks = note.totalChunks,
                target = IncomingChunkTarget.SharedNoteFile(note.remoteId)
            )
            val activeBuf = incomingBuffers[note.remoteId]
            if (activeBuf != null && !activeBuf.finalized.get() && activeBuf.chunks.size < note.totalChunks) {
                updateNoteProgress(note.remoteId, activeBuf.chunks.size, note.totalChunks)
                scheduleNoteRecoveryWatchdog(note.remoteId)
            }
        }
        recordActivity("Study note received", "\"${note.title}\" (${note.category})")
        notificationHelper.notifyIncomingNote(
            remoteId = note.remoteId,
            category = note.category,
            title = note.title,
            authorName = note.authorName,
            fileName = note.fileName,
            readyOffline = !expectsFile
        )
    }

    private suspend fun handleInboundCallSignal(
        sourceHex: String,
        hopsUsed: Int,
        signal: MeshAppPayload.CallSignal
    ) {
        when (signal.action) {
            "offer" -> {
                if (voiceCallManager.isBusy()) {
                    sendCallSignal(sourceHex, signal.callId, "busy")
                    return
                }
                sendCallSignal(sourceHex, signal.callId, "ringing")
                voiceCallManager.onIncomingOffer(signal, sourceHex, hopsUsed)
                recordActivity("Incoming call", "${signal.callerName} calling over Bluetooth ($hopsUsed hop(s))")
            }

            "ringing" -> {
                voiceCallManager.markOutgoingRinging(signal.callId)
            }

            "accept" -> {
                val outgoing = voiceCallManager.callState.value as? VoiceCallState.OutgoingRinging ?: return
                if (outgoing.callId != signal.callId) return
                val targetPeer = runCatching { PeerId(sourceHex) }.getOrNull() ?: return
                val remotePubKey = dao.getPeerByHexId(sourceHex)?.publicKeyBase64 ?: return
                val localPeer = session.getOrCreateLocalPeerId()
                val myKeys = keyPairStore.getOrCreateKeyPair()
                voiceCallManager.startActiveCall(
                    callId = signal.callId,
                    peerHexId = sourceHex,
                    peerName = outgoing.peerName,
                    peerInitials = outgoing.peerInitials,
                    peerColor = outgoing.peerColor,
                    hopsUsed = hopsUsed,
                    credentials = ActiveAudioCredentials(
                        localPeerHex = localPeer.value,
                        remotePeerId = targetPeer,
                        myPrivateKeyBase64 = myKeys.privateKeyBase64,
                        remotePublicKeyBase64 = remotePubKey
                    )
                )
                recordActivity("Call connected", "Active E2EE voice call with ${outgoing.peerName}")
            }

            "decline" -> {
                val current = voiceCallManager.callState.value
                if (current is VoiceCallState.OutgoingRinging && current.callId == signal.callId) {
                    voiceCallManager.endCall()
                    logCallEventInChat(sourceHex, "${current.peerName} declined Bluetooth call")
                    recordActivity("Call declined", "${current.peerName} declined")
                }
            }

            "busy" -> {
                val current = voiceCallManager.callState.value
                if (current is VoiceCallState.OutgoingRinging && current.callId == signal.callId) {
                    voiceCallManager.endCall()
                    logCallEventInChat(sourceHex, "${current.peerName} is busy on another call")
                    recordActivity("Peer busy", "${current.peerName} is on another call")
                }
            }

            "end" -> {
                val current = voiceCallManager.callState.value
                val matches = when (current) {
                    is VoiceCallState.Active -> current.callId == signal.callId
                    is VoiceCallState.IncomingRinging -> current.callId == signal.callId
                    is VoiceCallState.OutgoingRinging -> current.callId == signal.callId
                    VoiceCallState.Idle -> false
                }
                if (matches) {
                    val prev = voiceCallManager.endCall()
                    val label = when (prev) {
                        is VoiceCallState.Active -> {
                            "Bluetooth voice call · ${formatDurationLabel(System.currentTimeMillis() - prev.startedAtEpochMs)}"
                        }
                        is VoiceCallState.IncomingRinging -> "Missed Bluetooth voice call"
                        else -> "Bluetooth voice call ended"
                    }
                    logCallEventInChat(sourceHex, label)
                    recordActivity("Call ended", label)
                }
            }
        }
    }

    private suspend fun handleInboundFileOffer(sourceHex: String, offer: MeshAppPayload.FileOffer) {
        val peer = dao.getPeerByHexId(sourceHex)
        dao.upsertTransfer(
            FileTransferEntity(
                id = offer.transferId,
                direction = "incoming",
                peerId = peer?.id ?: "peer-$sourceHex",
                peerHexId = sourceHex,
                peerName = offer.senderName,
                peerInitials = offer.senderInitials,
                peerColor = offer.senderColor,
                filesJson = json.encodeToString(
                    listOf(TransferFileItem(offer.fileName, offer.sizeBytes, offer.mimeType))
                ),
                status = "waiting",
                progress = 0,
                displayTime = formatShortTime(offer.createdAtEpochMs),
                createdAt = offer.createdAtEpochMs
            )
        )
        registerIncomingTarget(
            transferId = offer.transferId,
            fileName = offer.fileName,
            totalChunks = offer.totalChunks.coerceAtLeast(1),
            target = IncomingChunkTarget.FileTransfer(offer.transferId)
        )
        recordActivity("Incoming file offer", "${offer.fileName} from ${offer.senderName}")
    }

    private suspend fun handleInboundFileResponse(response: MeshAppPayload.FileResponse) {
        val pending = outgoingFiles.remove(response.transferId) ?: return
        if (!response.accepted) {
            dao.updateTransferStatus(response.transferId, "declined", 0, formatShortTime(System.currentTimeMillis()))
            recordActivity("File declined", "${pending.fileName} declined by peer")
            return
        }

        scope.launch {
            val totalChunks = computeChunkCount(pending.bytes.size)
            val ok = streamFileChunks(
                transferId = response.transferId,
                bytes = pending.bytes,
                destination = pending.destination
            ) { sentChunks, total ->
                val progress = ((sentChunks.toDouble() / total) * 100).roundToInt().coerceIn(1, 100)
                val status = if (sentChunks >= total) "sent" else "sending"
                dao.updateTransferStatus(
                    response.transferId,
                    status,
                    progress,
                    formatShortTime(System.currentTimeMillis())
                )
            }
            if (ok) {
                recordActivity("Encrypted file sent", "${pending.fileName} ($totalChunks chunks)")
            } else {
                dao.updateTransferStatus(
                    response.transferId,
                    "failed",
                    0,
                    formatShortTime(System.currentTimeMillis())
                )
                recordActivity("File send failed", "${pending.fileName}: could not encrypt/send chunks")
            }
        }
    }

    private suspend fun handleInboundFileChunk(chunk: MeshAppPayload.FileChunk) {
        val bytes = try {
            Base64.decode(chunk.dataBase64, Base64.DEFAULT)
        } catch (_: Exception) {
            return
        }
        val buffer = incomingBuffers.computeIfAbsent(chunk.transferId) {
            IncomingChunkBuffer(totalChunks = chunk.totalChunks.coerceAtLeast(1))
        }
        if (buffer.totalChunks <= 0 && chunk.totalChunks > 0) {
            buffer.totalChunks = chunk.totalChunks
        }
        buffer.chunks[chunk.chunkIndex] = bytes
        buffer.lastChunkAtMs = System.currentTimeMillis()

        val currentTarget = buffer.target
        if (currentTarget is IncomingChunkTarget.FileTransfer && buffer.totalChunks > 0) {
            val progress = ((buffer.chunks.size.toDouble() / buffer.totalChunks) * 100)
                .roundToInt()
                .coerceIn(1, 99)
            if (buffer.chunks.size < buffer.totalChunks) {
                dao.updateTransferStatus(
                    currentTarget.transferId,
                    "sending",
                    progress,
                    formatShortTime(System.currentTimeMillis())
                )
            }
        } else if (currentTarget is IncomingChunkTarget.SharedNoteFile && buffer.totalChunks > 0) {
            updateNoteProgress(currentTarget.remoteId, buffer.chunks.size, buffer.totalChunks)
        }

        tryFinalizeIncomingBuffer(chunk.transferId, buffer)
    }

    private suspend fun handleInboundFileChunkRequest(
        sourceHex: String,
        request: MeshAppPayload.FileChunkRequest
    ) {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return
        val requesterPeer = runCatching { PeerId(sourceHex) }.getOrNull() ?: return
        val note = dao.getNoteByRemoteId(request.transferId) ?: return
        val localPath = note.localFilePath ?: return
        val file = File(localPath)
        if (!file.exists() || !file.isFile || file.length() > MAX_BLE_FILE_BYTES) return

        val serveKey = "$sourceHex:${request.transferId}:${request.missingIndices.take(4)}"
        val now = System.currentTimeMillis()
        val lastServe = lastChunkServeAt[serveKey] ?: 0L
        if (now - lastServe < CHUNK_SERVE_COOLDOWN_MS) return
        lastChunkServeAt[serveKey] = now

        val fileBytes = withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() } ?: return
        val totalChunks = computeChunkCount(fileBytes.size)
        val indices = if (request.missingIndices.isEmpty()) {
            (0 until totalChunks).toList()
        } else {
            request.missingIndices.filter { it in 0 until totalChunks }.distinct().sorted()
        }
        if (indices.isEmpty()) return

        recordActivity(
            "Resending note chunks",
            "${note.fileName ?: note.title} (${indices.size}/$totalChunks chunks -> ${sourceHex.take(8)}…)"
        )
        scope.launch {
            streamFileChunks(
                transferId = request.transferId,
                bytes = fileBytes,
                destination = requesterPeer,
                encryptDirect = false,
                chunkIndices = indices
            )
        }
    }

    private suspend fun registerIncomingTarget(
        transferId: String,
        fileName: String,
        totalChunks: Int,
        target: IncomingChunkTarget
    ) {
        val buffer = incomingBuffers.computeIfAbsent(transferId) {
            IncomingChunkBuffer()
        }
        buffer.fileName = fileName
        buffer.totalChunks = totalChunks.coerceAtLeast(1)
        buffer.target = target
        tryFinalizeIncomingBuffer(transferId, buffer)
    }

    private suspend fun tryFinalizeIncomingBuffer(
        transferId: String,
        buffer: IncomingChunkBuffer
    ) {
        val target = buffer.target ?: return
        val total = buffer.totalChunks
        if (total <= 0 || buffer.chunks.size < total) return
        if (!buffer.finalized.compareAndSet(false, true)) return

        incomingBuffers.remove(transferId)
        val output = ByteArrayOutputStream()
        for (i in 0 until total) {
            buffer.chunks[i]?.let { output.write(it) }
        }
        val assembledBytes = output.toByteArray()
        val resolvedName = buffer.fileName ?: "received_file.bin"
        val savedFile = saveRawBytesToFilesDir(resolvedName, assembledBytes)

        when (target) {
            is IncomingChunkTarget.FileTransfer -> {
                dao.updateTransferStatus(
                    transferId = target.transferId,
                    status = "received",
                    progress = 100,
                    displayTime = formatShortTime(System.currentTimeMillis()),
                    localFilePath = savedFile.absolutePath
                )
                recordActivity("File received", "$resolvedName saved to device")
            }

            is IncomingChunkTarget.ChatAttachment -> {
                dao.updateMessageAttachment(
                    messageId = target.messageId,
                    localPath = savedFile.absolutePath,
                    sizeLabel = "${formatFileSize(assembledBytes.size.toLong())} · Tap to open"
                )
                recordActivity("Chat file received", "$resolvedName ready to open")
            }

            is IncomingChunkTarget.SharedNoteFile -> {
                noteRecoveryJobs.remove(target.remoteId)?.cancel()
                clearNoteProgress(target.remoteId)
                dao.updateNoteLocalFile(
                    remoteId = target.remoteId,
                    localFilePath = savedFile.absolutePath,
                    availableOffline = true
                )
                recordActivity("Study note file received", "$resolvedName saved offline")
                dao.getNoteByRemoteId(target.remoteId)?.let { savedNote ->
                    notificationHelper.notifyIncomingNote(
                        remoteId = savedNote.remoteId,
                        category = savedNote.category,
                        title = savedNote.title,
                        authorName = savedNote.authorName,
                        fileName = savedNote.fileName ?: resolvedName,
                        readyOffline = true
                    )
                }
            }
        }
    }

    private suspend fun streamFileChunks(
        transferId: String,
        bytes: ByteArray,
        destination: PeerId?,
        encryptDirect: Boolean = true,
        chunkIndices: List<Int>? = null,
        onProgress: (suspend (sentChunks: Int, totalChunks: Int) -> Unit)? = null
    ): Boolean {
        val chunkSize = MeshAppPayloadCodec.MAX_RAW_CHUNK_BYTES
        val totalChunks = computeChunkCount(bytes.size)
        val indicesToSend = chunkIndices ?: (0 until totalChunks).toList()
        session.setHighThroughputMode(true)
        try {
            for ((sentIdx, index) in indicesToSend.withIndex()) {
                // Backpressure: wait while the BLE forwarding queue has >= 6 frames pending
                // so large notes/files NEVER overflow the 64-frame router queue and drop chunks.
                var waitedMs = 0L
                while (
                    session.isRunning() &&
                    session.readyPeers().isNotEmpty() &&
                    session.maxOutboundQueueDepth() >= MAX_QUEUED_CHUNKS_WATERMARK &&
                    waitedMs < 15_000L
                ) {
                    delay(50)
                    waitedMs += 50
                }
                if (!session.isRunning() || session.readyPeers().isEmpty()) {
                    return false
                }

                val start = index * chunkSize
                val end = (start + chunkSize).coerceAtMost(bytes.size)
                if (start >= bytes.size && bytes.isNotEmpty()) continue
                val slice = if (bytes.isEmpty()) ByteArray(0) else bytes.copyOfRange(start, end)
                val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                val chunkPayload = MeshAppPayload.FileChunk(
                    transferId = transferId,
                    chunkIndex = index,
                    totalChunks = totalChunks,
                    dataBase64 = b64
                )
                if (destination != null) {
                    val wireBytes = if (encryptDirect) {
                        val wrapped = wrapForDirectPeer(destination, chunkPayload)
                        if (wrapped !is E2eeWrapResult.Encrypted) {
                            return false
                        }
                        wrapped.wireBytes
                    } else {
                        MeshAppPayloadCodec.encode(chunkPayload)
                    }
                    session.sendMessage(destination, wireBytes) ?: return false
                } else {
                    session.sendBroadcast(MeshAppPayloadCodec.encode(chunkPayload)) ?: return false
                }
                onProgress?.invoke(sentIdx + 1, indicesToSend.size)
                delay(60)
            }
            return true
        } finally {
            if (voiceCallManager.callState.value !is VoiceCallState.Active) {
                session.setHighThroughputMode(false)
            }
        }
    }

    private fun updateNoteProgress(remoteId: String, received: Int, total: Int) {
        if (total <= 0) return
        _incomingNoteProgress.update { current ->
            current + (remoteId to (received.coerceAtMost(total) to total))
        }
    }

    private fun clearNoteProgress(remoteId: String) {
        _incomingNoteProgress.update { current -> current - remoteId }
    }

    private suspend fun sendMissingChunksRequest(
        remoteId: String,
        totalChunks: Int,
        haveIndices: Set<Int>
    ) {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return
        val missing = if (haveIndices.isEmpty()) {
            emptyList()
        } else {
            (0 until totalChunks).filter { it !in haveIndices }.take(MAX_RECOVERY_BATCH_CHUNKS)
        }
        val requestPayload = MeshAppPayload.FileChunkRequest(
            transferId = remoteId,
            missingIndices = missing
        )
        val encoded = MeshAppPayloadCodec.encode(requestPayload)
        val knownSender = noteSenderByRemoteId[remoteId]?.let { runCatching { PeerId(it) }.getOrNull() }
        if (knownSender != null) {
            session.sendMessage(knownSender, encoded)
        } else {
            session.sendBroadcast(encoded)
        }
    }

    private fun scheduleNoteRecoveryWatchdog(remoteId: String) {
        noteRecoveryJobs[remoteId]?.cancel()
        noteRecoveryJobs[remoteId] = scope.launch {
            var stallAttempts = 0
            while (stallAttempts < 20) {
                delay(3_500L)
                val buffer = incomingBuffers[remoteId] ?: break
                if (buffer.finalized.get()) break
                val total = buffer.totalChunks
                if (total <= 0 || buffer.chunks.size >= total) break

                val quietMs = System.currentTimeMillis() - buffer.lastChunkAtMs
                if (quietMs < 3_000L) {
                    // Chunks are still actively streaming in; reset stall counter
                    stallAttempts = 0
                    continue
                }
                if (!session.isRunning() || session.readyPeers().isEmpty()) {
                    continue
                }
                stallAttempts++
                sendMissingChunksRequest(remoteId, total, buffer.chunks.keys.toSet())
                recordActivity(
                    "Recovering study note",
                    "Requested missing chunks (${buffer.chunks.size}/$total received)"
                )
            }
            noteRecoveryJobs.remove(remoteId)
        }
    }

    private suspend fun requestIncompleteNotesFromPeer(peerHex: String) {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return
        val targetPeer = runCatching { PeerId(peerHex) }.getOrNull() ?: return
        val incomplete = dao.getIncompleteNotes()
        for (note in incomplete) {
            val fileName = note.fileName ?: continue
            val existingBuffer = incomingBuffers[note.remoteId]
            val expectedTotal = existingBuffer?.totalChunks?.takeIf { it > 0 }
                ?: computeChunkCount(note.sizeBytes.toInt().coerceAtLeast(1))
            registerIncomingTarget(
                transferId = note.remoteId,
                fileName = fileName,
                totalChunks = expectedTotal,
                target = IncomingChunkTarget.SharedNoteFile(note.remoteId)
            )
            val have = incomingBuffers[note.remoteId]?.chunks?.keys?.toSet().orEmpty()
            if (have.size < expectedTotal) {
                updateNoteProgress(note.remoteId, have.size, expectedTotal)
                val missing = if (have.isEmpty()) {
                    emptyList()
                } else {
                    (0 until expectedTotal).filter { it !in have }.take(MAX_RECOVERY_BATCH_CHUNKS)
                }
                val req = MeshAppPayload.FileChunkRequest(
                    transferId = note.remoteId,
                    missingIndices = missing
                )
                session.sendMessage(targetPeer, MeshAppPayloadCodec.encode(req))
                scheduleNoteRecoveryWatchdog(note.remoteId)
                delay(120)
            }
        }
    }

    private suspend fun wrapForDirectPeer(
        destination: PeerId,
        payload: MeshAppPayload
    ): E2eeWrapResult {
        val plainBytes = try {
            MeshAppPayloadCodec.encode(payload)
        } catch (e: Exception) {
            return E2eeWrapResult.Failed(e.message ?: "Payload exceeds BLE packet limit")
        }
        val recipientPubKey = dao.getPeerByHexId(destination.value)?.publicKeyBase64
        if (recipientPubKey.isNullOrBlank()) {
            return E2eeWrapResult.MissingRecipientKey
        }
        return try {
            val localPeer = session.getOrCreateLocalPeerId()
            val myKeys = keyPairStore.getOrCreateKeyPair()
            val box = MeshE2eeCrypto.encrypt(
                myKeyPair = myKeys,
                recipientPublicKeyBase64 = recipientPubKey,
                senderPeerHex = localPeer.value,
                recipientPeerHex = destination.value,
                plaintext = plainBytes
            )
            val envelope = MeshAppPayload.EncryptedEnvelope(
                senderPublicKeyBase64 = box.senderPublicKeyBase64,
                ivBase64 = box.ivBase64,
                ciphertextBase64 = box.ciphertextBase64
            )
            E2eeWrapResult.Encrypted(MeshAppPayloadCodec.encode(envelope))
        } catch (e: Exception) {
            E2eeWrapResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun sendOwnProfileTo(destination: PeerId, isReply: Boolean = false) {
        if (!session.isRunning()) return
        val self = dao.getSelfUser() ?: return
        val peerId = session.getOrCreateLocalPeerId()
        val myKeys = keyPairStore.getOrCreateKeyPair()
        val payload = MeshAppPayload.Profile(
            peerHexId = peerId.value,
            fullName = self.fullName,
            initials = self.initials,
            avatarColor = self.avatarColor,
            roleLabel = self.roleLabel,
            campus = self.campus,
            publicKeyBase64 = myKeys.publicKeyBase64,
            isReply = isReply
        )
        session.sendMessage(destination, MeshAppPayloadCodec.encode(payload))
    }

    private suspend fun broadcastOwnProfile() {
        if (!session.isRunning()) return
        val self = dao.getSelfUser() ?: return
        val peerId = session.getOrCreateLocalPeerId()
        val myKeys = keyPairStore.getOrCreateKeyPair()
        val payload = MeshAppPayload.Profile(
            peerHexId = peerId.value,
            fullName = self.fullName,
            initials = self.initials,
            avatarColor = self.avatarColor,
            roleLabel = self.roleLabel,
            campus = self.campus,
            publicKeyBase64 = myKeys.publicKeyBase64,
            isReply = false
        )
        session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
    }

    /**
     * Re-broadcasts recent local announcements and study notes when a new peer
     * connects (or is discovered over multi-hop), so content posted while offline
     * automatically propagates across the BLE mesh. Receivers deduplicate by remoteId.
     */
    private suspend fun syncRecentBroadcastsForPeer(peerHex: String) {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return
        val syncedForPeer = syncedRemoteIdsByPeer.computeIfAbsent(peerHex) {
            ConcurrentHashMap.newKeySet()
        }

        val recentAnnouncements = dao.getRecentAnnouncements(limit = 10)
        var syncedCount = 0
        for (ann in recentAnnouncements) {
            if (!syncedForPeer.add(ann.remoteId)) continue
            val payload = MeshAppPayload.Announcement(
                remoteId = ann.remoteId,
                tag = ann.tag,
                title = ann.title,
                body = ann.body,
                authorName = ann.authorName,
                authorInitials = ann.authorInitials,
                authorColor = ann.authorColor,
                createdAtEpochMs = ann.createdAt
            )
            runCatching {
                session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
                syncedCount++
            }
            delay(80)
        }

        val recentNotes = dao.getRecentNotes(limit = 5)
        for (note in recentNotes) {
            if (!syncedForPeer.add(note.remoteId)) continue
            val fileBytes = note.localFilePath?.let { path ->
                val f = File(path)
                if (f.exists() && f.isFile && f.length() <= MAX_BLE_FILE_BYTES) {
                    withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() }
                } else {
                    null
                }
            }
            val totalChunks = if (fileBytes != null) computeChunkCount(fileBytes.size) else 0
            val payload = MeshAppPayload.SharedNote(
                remoteId = note.remoteId,
                category = note.category,
                title = note.title,
                description = note.description,
                noteType = note.noteType,
                authorName = note.authorName,
                authorInitials = note.authorInitials,
                authorColor = note.authorColor,
                fileName = note.fileName,
                mimeType = note.mimeType,
                sizeBytes = note.sizeBytes,
                sizeLabel = note.sizeLabel,
                createdAtEpochMs = note.createdAt,
                totalChunks = totalChunks
            )
            runCatching {
                session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
                syncedCount++
            }
            if (fileBytes != null && totalChunks > 0) {
                delay(250L)
                streamFileChunks(
                    transferId = note.remoteId,
                    bytes = fileBytes,
                    destination = null
                )
            }
            delay(80)
        }

        requestIncompleteNotesFromPeer(peerHex)

        if (syncedCount > 0) {
            recordActivity("Offline sync complete", "Shared $syncedCount announcement/note item(s) across mesh")
        }
    }

    private data class GroupSendResult(
        val sentKeys: List<String>,
        val missingKeys: Int,
        val totalOtherMembers: Int,
        val errorMessage: String? = null
    )

    private fun isCustomPrivateGroup(conv: ConversationEntity): Boolean =
        conv.isGroup && conv.id != BitChatInitialData.CAMPUS_BROADCAST_ID

    private fun parseGroupMembers(jsonStr: String): List<GroupMemberItem> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<GroupMemberItem>>(jsonStr) }
            .getOrDefault(emptyList())
    }

    private fun encodeGroupMembers(members: List<GroupMemberItem>): String =
        json.encodeToString(members)

    private fun groupRelaySummary(memberCount: Int): String =
        "Private E2EE group · $memberCount member${if (memberCount == 1) "" else "s"}"

    private fun groupStatusLabel(memberCount: Int): String =
        "$memberCount member${if (memberCount == 1) "" else "s"} · E2EE BLE group"

    private fun formatGroupMemberNames(members: List<GroupMemberItem>): String {
        val names = members.map { it.fullName }
        return when {
            names.isEmpty() -> "Private BLE group"
            names.size <= 3 -> names.joinToString(", ")
            else -> "${names.take(3).joinToString(", ")} +${names.size - 3}"
        }
    }

    private suspend fun sendGroupSyncToMembers(
        groupId: String,
        title: String,
        avatarColor: String,
        creatorPeerHexId: String,
        members: List<GroupMemberItem>,
        updatedAtEpochMs: Long,
        action: String,
        actorName: String,
        targetPeerHexes: List<String>
    ): Int {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return 0
        val payload = MeshAppPayload.GroupSync(
            groupId = groupId,
            title = title,
            avatarColor = avatarColor,
            creatorPeerHexId = creatorPeerHexId,
            members = members.map {
                MeshAppPayload.GroupMemberPayload(
                    peerHexId = it.peerHexId,
                    fullName = it.fullName,
                    initials = it.initials,
                    avatarColor = it.avatarColor
                )
            },
            updatedAtEpochMs = updatedAtEpochMs,
            action = action,
            actorName = actorName
        )
        var sent = 0
        for (hex in targetPeerHexes) {
            val targetPeer = runCatching { PeerId(hex) }.getOrNull() ?: continue
            when (val wrapped = wrapForDirectPeer(targetPeer, payload)) {
                is E2eeWrapResult.Encrypted -> {
                    if (session.sendMessage(targetPeer, wrapped.wireBytes) != null) {
                        sent++
                    }
                }
                E2eeWrapResult.MissingRecipientKey -> sendOwnProfileTo(targetPeer)
                is E2eeWrapResult.Failed -> Unit
            }
        }
        return sent
    }

    private suspend fun sendE2eeGroupChatPayload(
        conv: ConversationEntity,
        payload: MeshAppPayload.Chat,
        attachmentTransferId: String?,
        attachmentBytes: ByteArray?,
        existingMessageId: Long? = null
    ): GroupSendResult {
        val localPeer = session.getOrCreateLocalPeerId()
        val otherHexes = parseGroupMembers(conv.memberListJson)
            .map { it.peerHexId }
            .filter { it != localPeer.value }
            .distinct()
        if (otherHexes.isEmpty()) {
            return GroupSendResult(emptyList(), 0, 0, "Add members to this group to send messages")
        }

        val sentKeys = mutableListOf<String>()
        val attachmentRecipients = mutableListOf<PeerId>()
        var missingKeys = 0

        for (hex in otherHexes) {
            val targetPeer = runCatching { PeerId(hex) }.getOrNull() ?: continue
            when (val wrapped = wrapForDirectPeer(targetPeer, payload)) {
                is E2eeWrapResult.Encrypted -> {
                    val key = session.sendMessage(targetPeer, wrapped.wireBytes)?.toString()
                    if (key != null) {
                        sentKeys.add(key)
                        attachmentRecipients.add(targetPeer)
                        if (existingMessageId != null) {
                            groupPacketToMessageId[key] = existingMessageId
                        }
                    }
                }
                E2eeWrapResult.MissingRecipientKey -> {
                    missingKeys++
                    sendOwnProfileTo(targetPeer)
                }
                is E2eeWrapResult.Failed -> Unit
            }
        }

        if (attachmentTransferId != null && attachmentBytes != null && attachmentRecipients.isNotEmpty()) {
            scope.launch {
                for (recipient in attachmentRecipients) {
                    streamFileChunks(
                        transferId = attachmentTransferId,
                        bytes = attachmentBytes,
                        destination = recipient
                    )
                }
            }
        }

        val errorMsg = when {
            sentKeys.isNotEmpty() -> null
            missingKeys > 0 -> "Syncing group members' encryption keys — try again in a moment"
            else -> "No group members reachable over BLE mesh yet"
        }
        return GroupSendResult(sentKeys, missingKeys, otherHexes.size, errorMsg)
    }

    private suspend fun syncCustomGroupsForPeer(peerHex: String) {
        if (!session.isRunning() || session.readyPeers().isEmpty()) return
        val normalized = peerHex.lowercase(Locale.ROOT)
        val targetPeer = runCatching { PeerId(normalized) }.getOrNull() ?: return
        val self = dao.getSelfUser() ?: return
        val localPeer = session.getOrCreateLocalPeerId()
        val syncedForPeer = syncedRemoteIdsByPeer.computeIfAbsent(normalized) {
            ConcurrentHashMap.newKeySet()
        }

        val groups = dao.getCustomGroups()
        for (group in groups) {
            val members = parseGroupMembers(group.memberListJson)
            if (members.none { it.peerHexId == normalized }) continue
            val syncKey = "grp:${group.id}:${group.title.hashCode()}:${group.memberListJson.hashCode()}"
            if (syncedForPeer.add(syncKey)) {
                sendGroupSyncToMembers(
                    groupId = group.id,
                    title = group.title,
                    avatarColor = group.avatarColor,
                    creatorPeerHexId = localPeer.value,
                    members = members,
                    updatedAtEpochMs = group.lastActivityAt,
                    action = "update",
                    actorName = self.fullName,
                    targetPeerHexes = listOf(normalized)
                )
                delay(80)
            }
            flushQueuedMessages(group.id, targetPeer)
        }
    }

    private fun computeChunkCount(byteLength: Int): Int {
        return max(1, ceil(byteLength.toDouble() / MeshAppPayloadCodec.MAX_RAW_CHUNK_BYTES).toInt())
    }

    private fun inferMimeType(fileName: String, providedMime: String?): String {
        if (!providedMime.isNullOrBlank() && providedMime != "application/octet-stream" && providedMime != "*/*") {
            return providedMime
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "*/*"
    }

    private suspend fun persistLocalFile(picked: PickedLocalFile): String? = withContext(Dispatchers.IO) {
        val bytes = readPickedFileBytes(picked) ?: return@withContext null
        saveRawBytesToFilesDir(picked.name, bytes).absolutePath
    }

    private suspend fun readPickedFileBytes(picked: PickedLocalFile): ByteArray? = withContext(Dispatchers.IO) {
        if (picked.rawBytes != null) return@withContext picked.rawBytes
        val uri = picked.uri ?: return@withContext null
        try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveRawBytesToFilesDir(fileName: String, bytes: ByteArray): File {
        val dir = File(context.filesDir, "bitchat_files").apply { mkdirs() }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "${System.currentTimeMillis()}_$safeName")
        target.writeBytes(bytes)
        return target
    }

    private fun recordActivity(title: String, detail: String) {
        val item = MeshActivityItem(
            timestamp = formatShortTime(System.currentTimeMillis()),
            title = title,
            detail = detail
        )
        _meshActivity.update { current -> (listOf(item) + current).take(50) }
    }

    companion object {
        const val MAX_BLE_FILE_BYTES: Int = 512 * 1024
        private const val PROFILE_REPLY_COOLDOWN_MS: Long = 10_000L
        private const val MAX_QUEUED_CHUNKS_WATERMARK: Int = 6
        private const val MAX_RECOVERY_BATCH_CHUNKS: Int = 16
        private const val CHUNK_SERVE_COOLDOWN_MS: Long = 2_000L

        fun formatShortTime(epochMs: Long): String {
            return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochMs))
        }

        fun formatFileSize(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            if (bytes < 1024L * 1024L) return "${max(1L, (bytes / 1024.0).roundToInt().toLong())} KB"
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }

        fun computeInitials(name: String): String {
            val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                parts.isEmpty() -> "ME"
                parts.size == 1 -> parts[0].take(2).uppercase(Locale.ROOT)
                else -> "${parts[0].first()}${parts[1].first()}".uppercase(Locale.ROOT)
            }
        }

        fun fileExtensionBadge(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
            return if (ext.isEmpty()) "FILE" else ext.take(4)
        }

        fun avatarColorForPeer(seed: String): String {
            val palette = listOf("avatar-maya", "avatar-rohan", "avatar-prof", "avatar-anika", "avatar-study")
            val index = (seed.hashCode().toLong() and 0x7fffffffL).toInt() % palette.size
            return palette[index]
        }
    }
}

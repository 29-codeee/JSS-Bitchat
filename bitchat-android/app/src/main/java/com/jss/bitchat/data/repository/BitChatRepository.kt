package com.jss.bitchat.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.FileProvider
import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import com.jss.bitchat.core.protocol.MeshAppPayloadCodec
import com.jss.bitchat.core.protocol.ProtocolLimits
import com.jss.bitchat.core.security.LocalKeyPairStore
import com.jss.bitchat.core.security.MeshE2eeCrypto
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.data.local.db.BitChatDao
import com.jss.bitchat.data.local.db.BitChatInitialData
import com.jss.bitchat.data.local.db.ConversationEntity
import com.jss.bitchat.data.local.db.FileTransferEntity
import com.jss.bitchat.data.local.db.MessageEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.RelayHopItem
import com.jss.bitchat.data.local.db.SharedNoteEntity
import com.jss.bitchat.data.local.db.TransferFileItem
import com.jss.bitchat.service.MeshSessionController
import com.jss.bitchat.service.MeshSessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    private val keyPairStore: LocalKeyPairStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _meshActivity = MutableStateFlow<List<MeshActivityItem>>(emptyList())
    val meshActivity: StateFlow<List<MeshActivityItem>> = _meshActivity.asStateFlow()

    private data class OutgoingPendingFile(
        val destination: PeerId,
        val fileName: String,
        val bytes: ByteArray
    )

    private data class IncomingChunkBuffer(
        val fileName: String,
        val totalChunks: Int,
        val chunks: ConcurrentHashMap<Int, ByteArray> = ConcurrentHashMap()
    )

    private val outgoingFiles = ConcurrentHashMap<String, OutgoingPendingFile>()
    private val incomingBuffers = ConcurrentHashMap<String, IncomingChunkBuffer>()
    private val earlyAcks = ConcurrentHashMap.newKeySet<String>()

    val meshSessionState: StateFlow<MeshSessionState> = session.state
    val selfProfile: Flow<PeerEntity?> = dao.observeSelfUser()
    val peers: Flow<List<PeerEntity>> = dao.observePeers()
    val conversations: Flow<List<ConversationEntity>> = dao.observeConversations()
    val announcements: Flow<List<AnnouncementEntity>> = dao.observeAnnouncements()
    val notes: Flow<List<SharedNoteEntity>> = dao.observeNotes()
    val transfers: Flow<List<FileTransferEntity>> = dao.observeTransfers()

    init {
        scope.launch {
            ensureInitialized()
        }
        observeMeshLifecycle()
        observeLinkEvents()
        observeMeshEvents()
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
        return ActionResult.Success("Renamed to $cleanName")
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
            sentAtEpochMs = msg.createdAt
        )

        val msgKey = if (conv.isGroup) {
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
        } else {
            val targetPeer = conv.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
                ?: return ActionResult.Error("Peer ID unavailable")
            val (wireBytes, _) = wrapForDirectPeer(targetPeer, payload)
            session.sendMessage(targetPeer, wireBytes)
        } ?: return ActionResult.Error("BLE mesh is not running")

        val keyHex = msgKey.toString()
        val status = if (earlyAcks.remove(keyHex)) "delivered" else "relayed"
        dao.updateMessagePacketAndStatus(msg.id, keyHex, status)
        return ActionResult.Success("Resent over BLE mesh")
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

        val savedAttachmentPath = attachment?.let { persistLocalFile(it) }
        val attachmentBadge = attachment?.let { fileExtensionBadge(it.name) }
        val attachmentSizeLabel = attachment?.let { "${formatFileSize(it.sizeBytes)} · Tap to open" }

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
            sentAtEpochMs = now
        )

        val encoded = MeshAppPayloadCodec.encode(payload)
        var packetIdHex: String? = null
        var deliveryStatus = "queued"
        var feedback = "Queued offline — will send when BLE peers connect"

        if (session.isRunning()) {
            val connectedCount = session.readyPeers().size
            if (conv.isGroup) {
                if (connectedCount > 0) {
                    packetIdHex = session.sendBroadcast(encoded)?.toString()
                    deliveryStatus = "relayed"
                    feedback = "Broadcast to $connectedCount BLE peer${if (connectedCount == 1) "" else "s"}"
                    recordActivity("Broadcast chat", "Sent to ${conv.title} ($connectedCount peer(s))")
                }
            } else {
                val targetPeer = conv.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
                if (targetPeer != null && targetPeer != PeerId.BROADCAST && connectedCount > 0) {
                    val (wireBytes, isEncrypted) = wrapForDirectPeer(targetPeer, payload)
                    packetIdHex = session.sendMessage(targetPeer, wireBytes)?.toString()
                    deliveryStatus = "relayed"
                    feedback = if (isEncrypted) {
                        "Sent E2E encrypted over BLE mesh — awaiting ACK"
                    } else {
                        "Sent over BLE mesh — awaiting delivery ACK"
                    }
                    recordActivity(
                        if (isEncrypted) "E2EE BLE message sent" else "BLE message sent",
                        "To ${conv.title} (${targetPeer.value.take(8)}…)"
                    )
                }
            }
        }

        val resolvedDeliveryStatus = if (packetIdHex != null && earlyAcks.remove(packetIdHex)) {
            "delivered"
        } else {
            deliveryStatus
        }

        dao.insertMessage(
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
        return ActionResult.Success("Saved locally (start BLE Mesh to broadcast to nearby phones)")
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

        val now = System.currentTimeMillis()
        val remoteId = "note-${UUID.randomUUID()}"
        val savedPath = pickedFile?.let { persistLocalFile(it) }
        val sizeBytes = pickedFile?.sizeBytes ?: cleanDesc.toByteArray().size.toLong()
        val sizeLabel = formatFileSize(sizeBytes)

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
                createdAtEpochMs = now
            )
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            recordActivity("Study note broadcast", "\"$cleanTitle\" shared to ${session.readyPeers().size} peer(s)")
            return ActionResult.Success("Shared note broadcast across BLE mesh")
        }
        return ActionResult.Success("Saved offline on device")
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

        val firstFile = files.first()
        val rawBytes = readPickedFileBytes(firstFile)
            ?: return ActionResult.Error("Could not read ${firstFile.name}")

        if (rawBytes.size > MAX_BLE_FILE_BYTES) {
            return ActionResult.Error(
                "File exceeds ${formatFileSize(MAX_BLE_FILE_BYTES.toLong())} BLE transfer limit"
            )
        }

        val now = System.currentTimeMillis()
        val transferId = "out-${UUID.randomUUID().toString().take(8)}"
        val localCopyPath = saveRawBytesToFilesDir(firstFile.name, rawBytes).absolutePath
        val fileItems = listOf(TransferFileItem(firstFile.name, rawBytes.size.toLong(), firstFile.mimeType))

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

        val totalChunks = max(1, ceil(rawBytes.size.toDouble() / MeshAppPayloadCodec.MAX_RAW_CHUNK_BYTES).toInt())
        outgoingFiles[transferId] = OutgoingPendingFile(
            destination = targetPeerId,
            fileName = firstFile.name,
            bytes = rawBytes
        )
        val offer = MeshAppPayload.FileOffer(
            transferId = transferId,
            fileName = firstFile.name,
            mimeType = firstFile.mimeType,
            sizeBytes = rawBytes.size.toLong(),
            totalChunks = totalChunks,
            senderName = self.fullName,
            senderInitials = self.initials,
            senderColor = self.avatarColor,
            createdAtEpochMs = now
        )
        val (offerWire, _) = wrapForDirectPeer(targetPeerId, offer)
        session.sendMessage(targetPeerId, offerWire)
        recordActivity("File offer sent", "${firstFile.name} ($totalChunks chunks) -> ${peer.fullName}")
        return ActionResult.Success("Offer sent to ${peer.fullName} — waiting for them to accept")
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
        val (responseWire, _) = wrapForDirectPeer(peerId, response)
        session.sendMessage(peerId, responseWire)
        if (accept) {
            dao.updateTransferStatus(transferId, "sending", 5, formatShortTime(System.currentTimeMillis()))
            recordActivity("Transfer accepted", "Receiving files from ${transfer.peerName}")
            return ActionResult.Success("Accepted — receiving chunks over BLE…")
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
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, mimeType ?: "*/*")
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
                        dao.clearAllBleConnectedFlags()
                        recordActivity("Mesh stopped", "BLE advertising & scanning paused")
                    }
                    is MeshSessionState.Failed -> {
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
                            sendOwnProfileTo(event.peerId)
                            broadcastOwnProfile()
                            flushQueuedMessages(convId, event.peerId)
                            flushQueuedMessages(BitChatInitialData.CAMPUS_BROADCAST_ID, null)
                        }
                    }

                    is LinkEvent.Disconnected -> {
                        val hex = event.peerId.value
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

        for (msg in queued) {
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
                sentAtEpochMs = msg.createdAt
            )
            val msgKey = if (conv.isGroup || targetPeer == null) {
                session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            } else {
                val (wireBytes, _) = wrapForDirectPeer(targetPeer, payload)
                session.sendMessage(targetPeer, wireBytes)
            }
            if (msgKey != null) {
                dao.updateMessagePacketAndStatus(msg.id, msgKey.toString(), "relayed")
            }
        }
        recordActivity("Outbox flushed", "Sent ${queued.size} queued message(s) to ${conv.title}")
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
                // Remember sender's public key for encrypted replies
                dao.getPeerByHexId(sourceHex)?.let { existing ->
                    if (existing.publicKeyBase64 != decoded.senderPublicKeyBase64) {
                        dao.upsertPeer(existing.copy(publicKeyBase64 = decoded.senderPublicKeyBase64))
                    }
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
            is MeshAppPayload.Announcement -> handleInboundAnnouncement(decoded)
            is MeshAppPayload.SharedNote -> handleInboundNote(decoded)
            is MeshAppPayload.FileOffer -> handleInboundFileOffer(sourceHex, decoded)
            is MeshAppPayload.FileResponse -> handleInboundFileResponse(decoded)
            is MeshAppPayload.FileChunk -> handleInboundFileChunk(decoded)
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
        runCatching { PeerId(sourceHex) }.getOrNull()?.let { targetPeer ->
            flushQueuedMessages(convId, targetPeer)
        }
    }

    private suspend fun handleInboundChat(
        sourceHex: String,
        msgKeyHex: String,
        hopsUsed: Int,
        chat: MeshAppPayload.Chat
    ) {
        if (dao.getMessageByPacketId(msgKeyHex) != null) return

        val convId = if (chat.isGroup) {
            val existingGroup = dao.getConversationById(chat.conversationId)
            if (existingGroup == null) {
                dao.upsertConversation(
                    ConversationEntity(
                        id = chat.conversationId,
                        title = chat.groupTitle ?: "Campus Broadcast",
                        initials = computeInitials(chat.groupTitle ?: "CB"),
                        avatarColor = "avatar-study",
                        roleLabel = "Group · BLE Mesh Broadcast",
                        statusLabel = "Multi-hop broadcast channel",
                        isGroup = true,
                        memberCount = 2,
                        unread = true,
                        lastMessagePreview = chat.text,
                        displayTime = formatShortTime(chat.sentAtEpochMs),
                        relaySummary = "Group mesh broadcast · $hopsUsed relay hop(s)",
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

        dao.insertMessage(
            MessageEntity(
                packetId = msgKeyHex,
                conversationId = convId,
                senderId = sourceHex,
                senderName = chat.senderName,
                entryType = "message",
                body = chat.text.ifEmpty { null },
                hasAttachment = chat.attachmentName != null,
                attachmentName = chat.attachmentName,
                attachmentBadge = chat.attachmentBadge,
                attachmentSizeLabel = chat.attachmentSizeLabel,
                deliveryStatus = "delivered",
                displayTime = formatShortTime(chat.sentAtEpochMs),
                createdAt = chat.sentAtEpochMs
            )
        )

        val preview = if (chat.isGroup) "${chat.senderName}: ${chat.text}" else chat.text
        dao.updateConversationPreview(
            conversationId = convId,
            preview = preview.ifEmpty { "Shared ${chat.attachmentName ?: "file"}" },
            displayTime = formatShortTime(chat.sentAtEpochMs),
            lastActivityAt = chat.sentAtEpochMs,
            unread = true
        )
        recordActivity("Message received", "From ${chat.senderName} ($hopsUsed hop(s))")
    }

    private suspend fun handleInboundAnnouncement(ann: MeshAppPayload.Announcement) {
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
    }

    private suspend fun handleInboundNote(note: MeshAppPayload.SharedNote) {
        if (dao.getNoteByRemoteId(note.remoteId) != null) return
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
                availableOffline = true,
                displayDate = formatShortTime(note.createdAtEpochMs),
                createdAt = note.createdAtEpochMs
            )
        )
        recordActivity("Study note received", "\"${note.title}\" (${note.category})")
    }

    private suspend fun handleInboundFileOffer(sourceHex: String, offer: MeshAppPayload.FileOffer) {
        incomingBuffers[offer.transferId] = IncomingChunkBuffer(
            fileName = offer.fileName,
            totalChunks = offer.totalChunks.coerceAtLeast(1)
        )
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
            val chunkSize = MeshAppPayloadCodec.MAX_RAW_CHUNK_BYTES
            val totalChunks = max(1, ceil(pending.bytes.size.toDouble() / chunkSize).toInt())
            for (index in 0 until totalChunks) {
                val start = index * chunkSize
                val end = (start + chunkSize).coerceAtMost(pending.bytes.size)
                val slice = pending.bytes.copyOfRange(start, end)
                val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                val chunkPayload = MeshAppPayload.FileChunk(
                    transferId = response.transferId,
                    chunkIndex = index,
                    totalChunks = totalChunks,
                    dataBase64 = b64
                )
                val (chunkWire, _) = wrapForDirectPeer(pending.destination, chunkPayload)
                session.sendMessage(pending.destination, chunkWire)
                val progress = (((index + 1).toDouble() / totalChunks) * 100).roundToInt().coerceIn(1, 100)
                val status = if (index + 1 >= totalChunks) "sent" else "sending"
                dao.updateTransferStatus(response.transferId, status, progress, formatShortTime(System.currentTimeMillis()))
                delay(40)
            }
            recordActivity("File sent over BLE", "${pending.fileName} ($totalChunks chunks)")
        }
    }

    private suspend fun handleInboundFileChunk(chunk: MeshAppPayload.FileChunk) {
        val buffer = incomingBuffers[chunk.transferId] ?: return
        val bytes = try {
            Base64.decode(chunk.dataBase64, Base64.DEFAULT)
        } catch (_: Exception) {
            return
        }
        buffer.chunks[chunk.chunkIndex] = bytes
        val progress = ((buffer.chunks.size.toDouble() / buffer.totalChunks) * 100)
            .roundToInt()
            .coerceIn(1, 99)

        if (buffer.chunks.size >= buffer.totalChunks) {
            incomingBuffers.remove(chunk.transferId)
            val output = ByteArrayOutputStream()
            for (i in 0 until buffer.totalChunks) {
                buffer.chunks[i]?.let { output.write(it) }
            }
            val savedFile = saveRawBytesToFilesDir(buffer.fileName, output.toByteArray())
            dao.updateTransferStatus(
                transferId = chunk.transferId,
                status = "received",
                progress = 100,
                displayTime = formatShortTime(System.currentTimeMillis()),
                localFilePath = savedFile.absolutePath
            )
            recordActivity("File received", "${buffer.fileName} saved to device")
        } else {
            dao.updateTransferStatus(chunk.transferId, "sending", progress, formatShortTime(System.currentTimeMillis()))
        }
    }

    private suspend fun wrapForDirectPeer(
        destination: PeerId,
        payload: MeshAppPayload
    ): Pair<ByteArray, Boolean> {
        val plainBytes = MeshAppPayloadCodec.encode(payload)
        val recipientPubKey = dao.getPeerByHexId(destination.value)?.publicKeyBase64
        if (recipientPubKey.isNullOrBlank()) {
            return plainBytes to false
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
            MeshAppPayloadCodec.encode(envelope) to true
        } catch (_: Exception) {
            plainBytes to false
        }
    }

    private suspend fun sendOwnProfileTo(destination: PeerId) {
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
            publicKeyBase64 = myKeys.publicKeyBase64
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
            publicKeyBase64 = myKeys.publicKeyBase64
        )
        session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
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

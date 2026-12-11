package com.jss.bitchat.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.jss.bitchat.core.mesh.LinkEvent
import com.jss.bitchat.core.mesh.MeshEvent
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.core.protocol.MeshAppPayload
import com.jss.bitchat.core.protocol.MeshAppPayloadCodec
import com.jss.bitchat.core.protocol.ProtocolLimits
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.data.local.db.BitChatDao
import com.jss.bitchat.data.local.db.BitChatSeedData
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

/**
 * Single source of truth integrating:
 * 1. The Bluetooth LE Mesh networking engine ([MeshSessionController])
 * 2. On-device offline persistence ([BitChatDao] / Room SQLite)
 * 3. Local file storage for shared notes and peer-to-peer file transfers
 *
 * Strictly obeys the integration contract: neither BLE code nor Compose UI
 * talks directly to the other or to Room.
 */
@Singleton
class BitChatRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: BitChatDao,
    private val session: MeshSessionController
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seedMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _meshActivity = MutableStateFlow<List<MeshActivityItem>>(emptyList())
    val meshActivity: StateFlow<List<MeshActivityItem>> = _meshActivity.asStateFlow()

    // In-memory staging for outgoing file offers awaiting peer acceptance,
    // and incoming chunks awaiting reassembly into local storage.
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

    suspend fun ensureInitialized() = seedMutex.withLock {
        val localPeerId = session.getOrCreateLocalPeerId()
        BitChatSeedData.seedIfEmpty(dao, localPeerId.value)
        // Always ensure self user carries the real installation PeerId.
        val self = dao.getSelfUser()
        if (self != null && self.peerHexId != localPeerId.value) {
            dao.upsertPeer(self.copy(peerHexId = localPeerId.value))
        }
    }

    // -------------------------------------------------------------------------
    // Outbound Actions (UI -> Room + BLE Mesh)
    // -------------------------------------------------------------------------

    suspend fun updateSelfProfile(fullName: String, roleLabel: String, campus: String) {
        ensureInitialized()
        val cleanName = fullName.trim().ifEmpty { "Campus Student" }
        val cleanRole = roleLabel.trim().ifEmpty { "Student" }
        val cleanCampus = campus.trim().ifEmpty { "JSS Campus" }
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
            isSelf = true,
            isNearby = true
        )).copy(
            peerHexId = localPeer.value,
            fullName = cleanName,
            initials = initials,
            roleLabel = cleanRole,
            campus = cleanCampus
        )
        dao.upsertPeer(updated)
        broadcastOwnProfile()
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
                statusLabel = if (existingPeer?.isBleConnected == true) "BLE Connected" else "Active now",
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
    ): Boolean {
        ensureInitialized()
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachment == null) return false

        val conv = dao.getConversationById(conversationId) ?: return false
        val self = dao.getSelfUser()
        val now = System.currentTimeMillis()
        val displayTime = formatShortTime(now)

        val savedAttachmentPath = attachment?.let { persistLocalFile(it) }
        val attachmentBadge = attachment?.let { fileExtensionBadge(it.name) }
        val attachmentSizeLabel = attachment?.let { "${formatFileSize(it.sizeBytes)} · Saved offline" }

        val payload = MeshAppPayload.Chat(
            conversationId = if (conv.isGroup) conv.id else (self?.peerHexId ?: "me"),
            isGroup = conv.isGroup,
            groupTitle = if (conv.isGroup) conv.title else null,
            senderName = self?.fullName ?: "Arjun Mehta",
            senderInitials = self?.initials ?: "AM",
            senderColor = self?.avatarColor ?: "avatar-me",
            text = trimmed,
            attachmentName = attachment?.name,
            attachmentBadge = attachmentBadge,
            attachmentSizeLabel = attachmentSizeLabel,
            sentAtEpochMs = now
        )

        var packetIdHex: String? = null
        var deliveryStatus = "queued"

        val encoded = MeshAppPayloadCodec.encode(payload)
        if (session.isRunning()) {
            if (conv.isGroup) {
                val msgKey = session.sendBroadcast(encoded)
                packetIdHex = msgKey?.toString()
                deliveryStatus = if (session.readyPeers().isNotEmpty()) "relayed" else "queued"
                recordActivity("Broadcast chat", "Sent to ${conv.title} (${session.readyPeers().size} peers)")
            } else {
                val targetHex = conv.peerHexId
                val targetPeer = targetHex?.let { runCatching { PeerId(it) }.getOrNull() }
                if (targetPeer != null && targetPeer != PeerId.BROADCAST) {
                    val msgKey = session.sendMessage(targetPeer, encoded)
                    packetIdHex = msgKey?.toString()
                    deliveryStatus = if (session.readyPeers().isNotEmpty()) "relayed" else "queued"
                    recordActivity("BLE message queued", "To ${conv.title} (${targetPeer.value.take(8)})")
                }
            }
        } else {
            deliveryStatus = "delivered" // Offline local demo mode when BLE service is stopped
        }

        dao.insertMessage(
            MessageEntity(
                packetId = packetIdHex ?: UUID.randomUUID().toString(),
                conversationId = conversationId,
                senderId = "me",
                senderName = self?.fullName ?: "Arjun Mehta",
                entryType = "message",
                body = trimmed.ifEmpty { null },
                hasAttachment = attachment != null,
                attachmentName = attachment?.name,
                attachmentBadge = attachmentBadge,
                attachmentSizeLabel = attachmentSizeLabel,
                attachmentLocalPath = savedAttachmentPath,
                deliveryStatus = deliveryStatus,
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
        return true
    }

    suspend fun postAnnouncement(tag: String, title: String, body: String): Boolean {
        ensureInitialized()
        val cleanTitle = title.trim()
        val cleanBody = body.trim()
        if (cleanTitle.isEmpty() || cleanBody.isEmpty()) return false

        val self = dao.getSelfUser()
        val now = System.currentTimeMillis()
        val remoteId = "ann-${UUID.randomUUID()}"

        dao.insertAnnouncement(
            AnnouncementEntity(
                remoteId = remoteId,
                tag = tag,
                title = cleanTitle,
                body = cleanBody,
                authorId = "me",
                authorName = self?.fullName ?: "Arjun Mehta",
                authorInitials = self?.initials ?: "AM",
                authorColor = self?.avatarColor ?: "avatar-me",
                featured = false,
                displayDate = "Just now",
                createdAt = now
            )
        )

        if (session.isRunning()) {
            val payload = MeshAppPayload.Announcement(
                remoteId = remoteId,
                tag = tag,
                title = cleanTitle,
                body = cleanBody,
                authorName = self?.fullName ?: "Arjun Mehta",
                authorInitials = self?.initials ?: "AM",
                authorColor = self?.avatarColor ?: "avatar-me",
                createdAtEpochMs = now
            )
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            recordActivity("Announcement broadcast", "\"$cleanTitle\" flooded across campus mesh")
        }
        return true
    }

    suspend fun shareNote(
        category: String,
        title: String,
        description: String,
        pickedFile: PickedLocalFile?
    ): Boolean {
        ensureInitialized()
        val cleanTitle = title.trim()
        val cleanDesc = description.trim()
        if (cleanTitle.isEmpty() || cleanDesc.isEmpty()) return false

        val self = dao.getSelfUser()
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
                authorName = self?.fullName ?: "Arjun Mehta",
                authorInitials = self?.initials ?: "AM",
                authorColor = self?.avatarColor ?: "avatar-me",
                fileName = pickedFile?.name,
                mimeType = pickedFile?.mimeType,
                sizeBytes = sizeBytes,
                sizeLabel = sizeLabel,
                localFilePath = savedPath,
                availableOffline = true,
                displayDate = "Just now",
                createdAt = now
            )
        )

        if (session.isRunning()) {
            val payload = MeshAppPayload.SharedNote(
                remoteId = remoteId,
                category = category,
                title = cleanTitle,
                description = cleanDesc,
                noteType = "Shared note",
                authorName = self?.fullName ?: "Arjun Mehta",
                authorInitials = self?.initials ?: "AM",
                authorColor = self?.avatarColor ?: "avatar-me",
                fileName = pickedFile?.name,
                mimeType = pickedFile?.mimeType,
                sizeBytes = sizeBytes,
                sizeLabel = sizeLabel,
                createdAtEpochMs = now
            )
            session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
            recordActivity("Note broadcast", "\"$cleanTitle\" shared across campus mesh")
        }
        return true
    }

    suspend fun sendFilesToPeer(peerId: String, files: List<PickedLocalFile>): Boolean {
        ensureInitialized()
        if (files.isEmpty()) return false
        val peer = dao.getPeerById(peerId) ?: dao.getPeerByHexId(peerId) ?: return false
        val self = dao.getSelfUser()
        val now = System.currentTimeMillis()

        val transferId = "out-${UUID.randomUUID().toString().take(8)}"
        val fileItems = files.map { TransferFileItem(it.name, it.sizeBytes, it.mimeType) }
        val firstFile = files.first()
        val localCopyPath = persistLocalFile(firstFile)
        val rawBytes = readPickedFileBytes(firstFile)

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
                progress = 5,
                localFilePath = localCopyPath,
                displayTime = "Just now",
                createdAt = now
            )
        )

        val targetPeerId = peer.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
        val canUseRealBle = session.isRunning() &&
            targetPeerId != null &&
            targetPeerId in session.readyPeers() &&
            rawBytes != null &&
            rawBytes.size <= MAX_BLE_FILE_BYTES

        if (canUseRealBle && targetPeerId != null && rawBytes != null) {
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
                senderName = self?.fullName ?: "Arjun Mehta",
                senderInitials = self?.initials ?: "AM",
                senderColor = self?.avatarColor ?: "avatar-me",
                createdAtEpochMs = now
            )
            session.sendMessage(targetPeerId, MeshAppPayloadCodec.encode(offer))
            recordActivity("File offer sent", "${firstFile.name} ($totalChunks chunks) -> ${peer.fullName}")
        } else {
            // Smooth offline/queued progress for non-connected demo peers or large files
            scope.launch {
                var progress = 15
                while (progress < 100) {
                    delay(220)
                    progress = (progress + 20).coerceAtMost(100)
                    val nextStatus = if (progress >= 100) "sent" else "sending"
                    dao.updateTransferStatus(transferId, nextStatus, progress, "Just now")
                }
            }
        }
        return true
    }

    suspend fun respondToIncomingTransfer(transferId: String, accept: Boolean) {
        val transfer = dao.getTransferById(transferId) ?: return
        if (transfer.status != "waiting") return

        val peerId = transfer.peerHexId?.let { runCatching { PeerId(it) }.getOrNull() }
        val isRealBleTransfer = peerId != null &&
            session.isRunning() &&
            incomingBuffers.containsKey(transferId)

        if (isRealBleTransfer && peerId != null) {
            val response = MeshAppPayload.FileResponse(transferId = transferId, accepted = accept)
            session.sendMessage(peerId, MeshAppPayloadCodec.encode(response))
            if (accept) {
                dao.updateTransferStatus(transferId, "sending", 5, "Just now")
                recordActivity("Transfer accepted", "Receiving files from ${transfer.peerName}")
            } else {
                incomingBuffers.remove(transferId)
                dao.updateTransferStatus(transferId, "declined", 0, "Just now")
                recordActivity("Transfer declined", "Declined transfer from ${transfer.peerName}")
            }
        } else {
            dao.updateTransferStatus(
                transferId = transferId,
                status = if (accept) "received" else "declined",
                progress = if (accept) 100 else 0,
                displayTime = "Just now"
            )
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

    // -------------------------------------------------------------------------
    // Inbound BLE Mesh Collectors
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
                                    campus = "JSS Campus",
                                    statusLabel = "BLE Connected",
                                    isSelf = false,
                                    isNearby = true,
                                    isBleConnected = true,
                                    signalBars = 5,
                                    lastSeenAt = System.currentTimeMillis()
                                )
                            )
                        }
                        startOrOpenPeerConversation(hex)
                        recordActivity("Peer connected", "BLE handshake ready with ${hex.take(8)}…")
                        broadcastOwnProfile()
                    }

                    is LinkEvent.Disconnected -> {
                        val hex = event.peerId.value
                        dao.updatePeerConnectivity(
                            peerHexId = hex,
                            connected = false,
                            nearby = false,
                            statusLabel = "Last seen just now",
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

    private fun observeMeshEvents() {
        scope.launch {
            session.meshEvents.collect { event ->
                ensureInitialized()
                when (event) {
                    is MeshEvent.MessageDelivered -> handleDeliveredPacket(event)

                    is MeshEvent.EndToEndAckReceived -> {
                        val msgHex = event.messageId.toString()
                        dao.updateMessageDeliveryStatus(msgHex, "delivered")
                        recordActivity(
                            "End-to-end ACK",
                            "Confirmed by ${event.acknowledgedBy.value.take(8)}…"
                        )
                    }

                    is MeshEvent.MessageDeliveryFailed -> {
                        val msgHex = event.messageId.toString()
                        dao.updateMessageDeliveryStatus(msgHex, "failed")
                        recordActivity(
                            "Delivery failed",
                            "No ACK from ${event.destination.value.take(8)}…"
                        )
                    }

                    is MeshEvent.PacketRelayed -> {
                        recordActivity(
                            "Packet relayed",
                            "Forwarded ${event.packetType} to ${event.forwardedTo.size} peer(s)"
                        )
                    }

                    is MeshEvent.TtlExpired -> {
                        recordActivity("TTL expired", "Dropped packet ${event.packetId.toString().take(8)}…")
                    }

                    is MeshEvent.PacketRejected -> {
                        recordActivity("Packet rejected", event.reason)
                    }

                    is MeshEvent.DuplicateDropped,
                    is MeshEvent.ForwardingQueueFull,
                    is MeshEvent.LinkSendFailed -> Unit
                }
            }
        }
    }

    private suspend fun handleDeliveredPacket(event: MeshEvent.MessageDelivered) {
        val sourceHex = event.source.value
        val msgKeyHex = event.messageId.toString()
        val hopsUsed = (ProtocolLimits.INITIAL_TTL - event.packet.ttl).coerceAtLeast(0)

        when (val decoded = MeshAppPayloadCodec.decode(event.packet.payload)) {
            is MeshAppPayload.Profile -> handleInboundProfile(sourceHex, decoded)
            is MeshAppPayload.Chat -> handleInboundChat(sourceHex, msgKeyHex, hopsUsed, decoded)
            is MeshAppPayload.Announcement -> handleInboundAnnouncement(decoded)
            is MeshAppPayload.SharedNote -> handleInboundNote(decoded)
            is MeshAppPayload.FileOffer -> handleInboundFileOffer(sourceHex, decoded)
            is MeshAppPayload.FileResponse -> handleInboundFileResponse(decoded)
            is MeshAppPayload.FileChunk -> handleInboundFileChunk(decoded)
            null -> {
                // Backward compatibility with plain UTF-8 text messages
                val rawText = event.packet.payload.toString(Charsets.UTF_8).trim()
                if (rawText.isNotEmpty()) {
                    val fallback = MeshAppPayload.Chat(
                        conversationId = sourceHex,
                        isGroup = false,
                        senderName = dao.getPeerByHexId(sourceHex)?.fullName ?: "Peer ${sourceHex.take(6).uppercase(Locale.ROOT)}",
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

    private suspend fun handleInboundProfile(sourceHex: String, profile: MeshAppPayload.Profile) {
        val existing = dao.getPeerByHexId(sourceHex)
        val peerId = existing?.id ?: "peer-$sourceHex"
        dao.upsertPeer(
            PeerEntity(
                id = peerId,
                peerHexId = sourceHex,
                fullName = profile.fullName,
                initials = profile.initials,
                avatarColor = profile.avatarColor,
                roleLabel = profile.roleLabel,
                campus = profile.campus,
                statusLabel = "BLE Connected",
                isSelf = false,
                isNearby = true,
                isBleConnected = true,
                signalBars = 5,
                lastSeenAt = System.currentTimeMillis()
            )
        )
        val existingConv = dao.getConversationByPeerHexId(sourceHex)
        if (existingConv != null) {
            dao.upsertConversation(
                existingConv.copy(
                    title = profile.fullName,
                    initials = profile.initials,
                    avatarColor = profile.avatarColor,
                    roleLabel = profile.roleLabel,
                    statusLabel = "BLE Connected"
                )
            )
        }
        recordActivity("Peer profile synced", "${profile.fullName} (${profile.roleLabel})")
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
                        title = chat.groupTitle ?: "Campus Group",
                        initials = computeInitials(chat.groupTitle ?: "CG"),
                        avatarColor = "avatar-study",
                        roleLabel = "Group · BLE Mesh Broadcast",
                        statusLabel = "Broadcast channel",
                        isGroup = true,
                        memberCount = 4,
                        unread = true,
                        lastMessagePreview = chat.text,
                        displayTime = "Just now",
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
            displayTime = "Just now",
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
                displayDate = "Just now",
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
                displayDate = "Just now",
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
                displayTime = "Just now",
                createdAt = offer.createdAtEpochMs
            )
        )
        recordActivity("Incoming file offer", "${offer.fileName} from ${offer.senderName}")
    }

    private suspend fun handleInboundFileResponse(response: MeshAppPayload.FileResponse) {
        val pending = outgoingFiles.remove(response.transferId) ?: return
        if (!response.accepted) {
            dao.updateTransferStatus(response.transferId, "declined", 0, "Just now")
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
                session.sendMessage(pending.destination, MeshAppPayloadCodec.encode(chunkPayload))
                val progress = (((index + 1).toDouble() / totalChunks) * 100).roundToInt().coerceIn(1, 100)
                val status = if (index + 1 >= totalChunks) "sent" else "sending"
                dao.updateTransferStatus(response.transferId, status, progress, "Just now")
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
                displayTime = "Just now",
                localFilePath = savedFile.absolutePath
            )
            recordActivity("File received", "${buffer.fileName} saved offline")
        } else {
            dao.updateTransferStatus(chunk.transferId, "sending", progress, "Just now")
        }
    }

    private suspend fun broadcastOwnProfile() {
        if (!session.isRunning()) return
        val self = dao.getSelfUser() ?: return
        val peerId = session.getOrCreateLocalPeerId()
        val payload = MeshAppPayload.Profile(
            peerHexId = peerId.value,
            fullName = self.fullName,
            initials = self.initials,
            avatarColor = self.avatarColor,
            roleLabel = self.roleLabel,
            campus = self.campus
        )
        session.sendBroadcast(MeshAppPayloadCodec.encode(payload))
    }

    // -------------------------------------------------------------------------
    // Local File Helpers & Telemetry
    // -------------------------------------------------------------------------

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
        // Practical cap for direct BLE GATT chunked transfer (~256 KB -> ~128 chunks)
        const val MAX_BLE_FILE_BYTES: Int = 256 * 1024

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

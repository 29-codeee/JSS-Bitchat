package com.jss.bitchat.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jss.bitchat.core.bluetooth.BlePermissions
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.data.local.db.ConversationEntity
import com.jss.bitchat.data.local.db.FileTransferEntity
import com.jss.bitchat.data.local.db.MessageEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.SharedNoteEntity
import com.jss.bitchat.data.repository.BitChatRepository
import com.jss.bitchat.data.repository.MeshActivityItem
import com.jss.bitchat.data.repository.PickedLocalFile
import com.jss.bitchat.service.MeshForegroundService
import com.jss.bitchat.service.MeshSessionState
import com.jss.bitchat.ui.mesh.MeshUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class AppTab(val label: String) {
    MESSAGES("Messages"),
    ANNOUNCEMENTS("Bulletin"),
    NOTES("Notes"),
    FILES("Files"),
    MESH("Mesh")
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: BitChatRepository
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(AppTab.MESSAGES)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _meshUiState = MutableStateFlow<MeshUiState>(MeshUiState.Stopped)
    val meshUiState: StateFlow<MeshUiState> = _meshUiState.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toasts = _toasts.asSharedFlow()

    val selfProfile: StateFlow<PeerEntity?> = repository.selfProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val peers: StateFlow<List<PeerEntity>> = repository.peers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val conversations: StateFlow<List<ConversationEntity>> = repository.conversations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val announcements: StateFlow<List<AnnouncementEntity>> = repository.announcements
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val notes: StateFlow<List<SharedNoteEntity>> = repository.notes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val transfers: StateFlow<List<FileTransferEntity>> = repository.transfers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val meshActivity: StateFlow<List<MeshActivityItem>> = repository.meshActivity

    val activeMessages: StateFlow<List<MessageEntity>> = _activeConversationId
        .flatMapLatest { convId ->
            if (convId == null) flowOf(emptyList()) else repository.observeMessages(convId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            repository.meshSessionState.collect { sessionState ->
                _meshUiState.value = when (sessionState) {
                    MeshSessionState.Stopped -> MeshUiState.Stopped
                    MeshSessionState.Starting -> MeshUiState.Starting
                    is MeshSessionState.Running -> MeshUiState.Running(
                        localPeerId = sessionState.localPeerId,
                        readyPeers = sessionState.readyPeers
                    )
                    is MeshSessionState.Failed -> MeshUiState.Failed(sessionState.reason)
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        if (tab != AppTab.MESSAGES) {
            _activeConversationId.value = null
        }
    }

    fun openConversation(conversationId: String) {
        _activeConversationId.value = conversationId
        _selectedTab.value = AppTab.MESSAGES
        viewModelScope.launch {
            repository.markConversationRead(conversationId)
        }
    }

    fun closeConversation() {
        _activeConversationId.value = null
    }

    fun openChatWithPeer(peerHexId: String) {
        viewModelScope.launch {
            val convId = repository.startOrOpenPeerConversation(peerHexId)
            _activeConversationId.value = convId
            _selectedTab.value = AppTab.MESSAGES
            repository.markConversationRead(convId)
        }
    }

    fun sendChatMessage(conversationId: String, text: String, attachmentUri: Uri? = null) {
        viewModelScope.launch {
            val picked = attachmentUri?.let { repository.inspectUri(it) }
            val ok = repository.sendChatMessage(conversationId, text, picked)
            if (ok) {
                val running = _meshUiState.value is MeshUiState.Running
                _toasts.tryEmit(
                    if (running) "Sent over Bluetooth LE mesh" else "Saved locally (start Mesh to sync over BLE)"
                )
            }
        }
    }

    fun postAnnouncement(tag: String, title: String, body: String) {
        viewModelScope.launch {
            val ok = repository.postAnnouncement(tag, title, body)
            if (ok) {
                val running = _meshUiState.value is MeshUiState.Running
                _toasts.tryEmit(
                    if (running) "Announcement broadcast across campus mesh" else "Announcement saved offline"
                )
            }
        }
    }

    fun shareNote(category: String, title: String, description: String, fileUri: Uri?) {
        viewModelScope.launch {
            val picked = fileUri?.let { repository.inspectUri(it) }
            val ok = repository.shareNote(category, title, description, picked)
            if (ok) {
                val running = _meshUiState.value is MeshUiState.Running
                _toasts.tryEmit(
                    if (running) "Study note shared across campus mesh" else "Study note saved for offline reading"
                )
            }
        }
    }

    fun inspectPickedUris(uris: List<Uri>): List<PickedLocalFile> =
        uris.map { repository.inspectUri(it) }

    fun sendFiles(peerId: String, files: List<PickedLocalFile>) {
        viewModelScope.launch {
            val ok = repository.sendFilesToPeer(peerId, files)
            if (ok) {
                _toasts.tryEmit("Transfer started (${files.size} file${if (files.size == 1) "" else "s"})")
            } else {
                _toasts.tryEmit("Select a peer and at least one file")
            }
        }
    }

    fun respondToTransfer(transferId: String, accept: Boolean) {
        viewModelScope.launch {
            repository.respondToIncomingTransfer(transferId, accept)
            _toasts.tryEmit(if (accept) "Accepted incoming file transfer" else "Transfer declined")
        }
    }

    fun clearCompletedTransfers() {
        viewModelScope.launch {
            repository.clearCompletedTransfers()
            _toasts.tryEmit("Completed transfer history cleared")
        }
    }

    fun updateSelfProfile(fullName: String, roleLabel: String, campus: String) {
        viewModelScope.launch {
            repository.updateSelfProfile(fullName, roleLabel, campus)
            _toasts.tryEmit("Profile updated")
        }
    }

    fun showToast(message: String) {
        _toasts.tryEmit(message)
    }

    // -------------------------------------------------------------------------
    // BLE Mesh Foreground Service & Permissions
    // -------------------------------------------------------------------------

    fun missingPermissions(): List<String> = BlePermissions.missingPermissions(context)

    fun optionalPermissions(): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
        val notification = Manifest.permission.POST_NOTIFICATIONS
        return if (
            ContextCompat.checkSelfPermission(context, notification) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            emptyList()
        } else {
            listOf(notification)
        }
    }

    fun startMesh() {
        val missing = BlePermissions.missingPermissions(context)
        if (missing.isNotEmpty()) {
            _meshUiState.value = MeshUiState.PermissionRequired(missing)
            return
        }

        _meshUiState.value = MeshUiState.Starting
        ContextCompat.startForegroundService(
            context,
            Intent(context, MeshForegroundService::class.java)
                .setAction(MeshForegroundService.ACTION_START)
        )
    }

    fun stopMesh() {
        context.stopService(Intent(context, MeshForegroundService::class.java))
        _meshUiState.value = MeshUiState.Stopped
    }

    fun onPermissionDenied(missing: List<String>) {
        _meshUiState.value = MeshUiState.PermissionRequired(missing)
    }
}

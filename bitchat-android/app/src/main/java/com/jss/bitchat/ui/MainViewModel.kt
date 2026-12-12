package com.jss.bitchat.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jss.bitchat.core.bluetooth.BlePermissions
import com.jss.bitchat.core.voice.VoiceCallState
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.data.local.db.ConversationEntity
import com.jss.bitchat.data.local.db.FileTransferEntity
import com.jss.bitchat.data.local.db.MessageEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.SharedNoteEntity
import com.jss.bitchat.data.repository.ActionResult
import com.jss.bitchat.data.repository.BitChatRepository
import com.jss.bitchat.data.repository.MeshActivityItem
import com.jss.bitchat.data.repository.PickedLocalFile
import com.jss.bitchat.service.BitChatNotificationHelper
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
    private val repository: BitChatRepository,
    private val notificationHelper: BitChatNotificationHelper
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(AppTab.MESSAGES)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _meshUiState = MutableStateFlow<MeshUiState>(MeshUiState.Stopped)
    val meshUiState: StateFlow<MeshUiState> = _meshUiState.asStateFlow()

    private val _isBluetoothEnabled = MutableStateFlow(queryBluetoothEnabled())
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    _isBluetoothEnabled.value = true
                    if (BlePermissions.missingPermissions(context).isEmpty() &&
                        _meshUiState.value !is MeshUiState.Running &&
                        _meshUiState.value !is MeshUiState.Starting
                    ) {
                        startMesh()
                    }
                }

                BluetoothAdapter.STATE_OFF,
                BluetoothAdapter.STATE_TURNING_OFF -> {
                    _isBluetoothEnabled.value = false
                    context.stopService(Intent(context, MeshForegroundService::class.java))
                    _meshUiState.value = MeshUiState.BluetoothDisabled
                }
            }
        }
    }

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toasts = _toasts.asSharedFlow()

    val initialized: StateFlow<Boolean> = repository.initialized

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
    val voiceCallState: StateFlow<VoiceCallState> = repository.voiceCallState
    val incomingNoteProgress: StateFlow<Map<String, Pair<Int, Int>>> = repository.incomingNoteProgress

    val activeMessages: StateFlow<List<MessageEntity>> = _activeConversationId
        .flatMapLatest { convId ->
            if (convId == null) flowOf(emptyList()) else repository.observeMessages(convId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        runCatching {
            context.registerReceiver(
                bluetoothStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            )
        }
        viewModelScope.launch {
            notificationHelper.navigationEvents.collect { nav ->
                when (nav.targetTab) {
                    BitChatNotificationHelper.TAB_ANNOUNCEMENTS -> selectTab(AppTab.ANNOUNCEMENTS)
                    BitChatNotificationHelper.TAB_NOTES -> selectTab(AppTab.NOTES)
                    BitChatNotificationHelper.TAB_MESSAGES -> {
                        if (!nav.conversationId.isNullOrBlank()) {
                            openConversation(nav.conversationId)
                        } else {
                            selectTab(AppTab.MESSAGES)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            _activeConversationId.collect { convId ->
                repository.setActiveViewingConversation(convId)
            }
        }
        viewModelScope.launch {
            repository.meshSessionState.collect { sessionState ->
                _meshUiState.value = when (sessionState) {
                    MeshSessionState.Stopped -> {
                        if (!queryBluetoothEnabled()) MeshUiState.BluetoothDisabled else MeshUiState.Stopped
                    }
                    MeshSessionState.Starting -> MeshUiState.Starting
                    is MeshSessionState.Running -> MeshUiState.Running(
                        localPeerId = sessionState.localPeerId,
                        readyPeers = sessionState.readyPeers
                    )
                    is MeshSessionState.Failed -> {
                        if (!queryBluetoothEnabled()) MeshUiState.BluetoothDisabled else MeshUiState.Failed(sessionState.reason)
                    }
                }
            }
        }
    }

    override fun onCleared() {
        runCatching { context.unregisterReceiver(bluetoothStateReceiver) }
        super.onCleared()
    }

    private fun queryBluetoothEnabled(): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return try {
            manager?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }
    }

    fun isBluetoothEnabledNow(): Boolean {
        val enabled = queryBluetoothEnabled()
        _isBluetoothEnabled.value = enabled
        return enabled
    }

    fun onBluetoothDisabled() {
        _isBluetoothEnabled.value = false
        _meshUiState.value = MeshUiState.BluetoothDisabled
    }

    private fun emitResult(result: ActionResult) {
        when (result) {
            is ActionResult.Success -> _toasts.tryEmit(result.message)
            is ActionResult.Error -> _toasts.tryEmit(result.message)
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

    fun createGroup(title: String, memberPeerHexIds: List<String>) {
        viewModelScope.launch {
            val (groupId, result) = repository.createGroup(title, memberPeerHexIds)
            emitResult(result)
            if (groupId != null) {
                _activeConversationId.value = groupId
                _selectedTab.value = AppTab.MESSAGES
            }
        }
    }

    fun addMembersToGroup(conversationId: String, memberPeerHexIds: List<String>) {
        viewModelScope.launch {
            emitResult(repository.addMembersToGroup(conversationId, memberPeerHexIds))
        }
    }

    fun leaveGroup(conversationId: String) {
        viewModelScope.launch {
            val result = repository.leaveGroup(conversationId)
            emitResult(result)
            if (result is ActionResult.Success && _activeConversationId.value == conversationId) {
                _activeConversationId.value = null
            }
        }
    }

    fun sendChatMessage(conversationId: String, text: String, attachmentUri: Uri? = null) {
        viewModelScope.launch {
            val picked = attachmentUri?.let { repository.inspectUri(it) }
            emitResult(repository.sendChatMessage(conversationId, text, picked))
        }
    }

    fun retryMessage(messageId: Long) {
        viewModelScope.launch {
            emitResult(repository.retryMessage(messageId))
        }
    }

    fun postAnnouncement(tag: String, title: String, body: String) {
        viewModelScope.launch {
            emitResult(repository.postAnnouncement(tag, title, body))
        }
    }

    fun shareNote(category: String, title: String, description: String, fileUri: Uri?) {
        viewModelScope.launch {
            val picked = fileUri?.let { repository.inspectUri(it) }
            emitResult(repository.shareNote(category, title, description, picked))
        }
    }

    fun requestNoteDownload(remoteId: String) {
        viewModelScope.launch {
            emitResult(repository.requestNoteFileDownload(remoteId))
        }
    }

    fun openLocalFile(localFilePath: String?, mimeType: String?) {
        emitResult(repository.openLocalFile(localFilePath, mimeType))
    }

    fun inspectPickedUris(uris: List<Uri>): List<PickedLocalFile> =
        uris.map { repository.inspectUri(it) }

    fun sendFiles(peerId: String, files: List<PickedLocalFile>) {
        viewModelScope.launch {
            emitResult(repository.sendFilesToPeer(peerId, files))
        }
    }

    fun respondToTransfer(transferId: String, accept: Boolean) {
        viewModelScope.launch {
            emitResult(repository.respondToIncomingTransfer(transferId, accept))
        }
    }

    fun clearCompletedTransfers() {
        viewModelScope.launch {
            repository.clearCompletedTransfers()
            _toasts.tryEmit("Completed transfer history cleared")
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            val result = repository.deleteConversation(conversationId)
            emitResult(result)
            if (result is ActionResult.Success &&
                _activeConversationId.value == conversationId &&
                conversationId != com.jss.bitchat.data.local.db.BitChatInitialData.CAMPUS_BROADCAST_ID
            ) {
                _activeConversationId.value = null
            }
        }
    }

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch {
            emitResult(repository.deleteMessage(messageId))
        }
    }

    fun deleteAnnouncement(id: Long) {
        viewModelScope.launch {
            emitResult(repository.deleteAnnouncement(id))
        }
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch {
            emitResult(repository.deleteNote(id))
        }
    }

    fun deleteFileTransfer(transferId: String) {
        viewModelScope.launch {
            emitResult(repository.deleteFileTransfer(transferId))
        }
    }

    fun updateSelfProfile(fullName: String, roleLabel: String, campus: String) {
        viewModelScope.launch {
            emitResult(repository.updateSelfProfile(fullName, roleLabel, campus))
        }
    }

    fun renameConversation(conversationId: String, newName: String) {
        viewModelScope.launch {
            emitResult(repository.renamePeerOrConversation(conversationId, newName))
        }
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startVoiceCall(peerHexId: String) {
        viewModelScope.launch {
            emitResult(repository.startVoiceCall(peerHexId))
        }
    }

    fun acceptIncomingCall() {
        viewModelScope.launch {
            emitResult(repository.acceptIncomingCall())
        }
    }

    fun declineIncomingCall() {
        viewModelScope.launch {
            repository.declineIncomingCall()
        }
    }

    fun endActiveCall() {
        viewModelScope.launch {
            repository.endActiveCall()
        }
    }

    fun toggleCallMute() = repository.toggleCallMute()
    fun toggleCallSpeaker() = repository.toggleCallSpeaker()
    fun toggleCallPttMode() = repository.toggleCallPttMode()
    fun setCallPttPressed(pressed: Boolean) = repository.setCallPttPressed(pressed)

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
        if (!isBluetoothEnabledNow()) {
            _meshUiState.value = MeshUiState.BluetoothDisabled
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

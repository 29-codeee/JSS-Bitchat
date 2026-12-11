package com.jss.bitchat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jss.bitchat.ui.components.BrandMark
import com.jss.bitchat.ui.components.MeshStatusPill
import com.jss.bitchat.ui.mesh.MeshUiState
import com.jss.bitchat.ui.screens.AnnouncementsScreen
import com.jss.bitchat.ui.screens.ChatThreadScreen
import com.jss.bitchat.ui.screens.ConversationListScreen
import com.jss.bitchat.ui.screens.FilesScreen
import com.jss.bitchat.ui.screens.MeshDashboardScreen
import com.jss.bitchat.ui.screens.NotesScreen
import com.jss.bitchat.ui.screens.OnboardingScreen
import com.jss.bitchat.ui.theme.CampusBg
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface

@Composable
fun BitChatApp(viewModel: MainViewModel = hiltViewModel()) {
    val initialized by viewModel.initialized.collectAsStateWithLifecycle()
    val selfProfile by viewModel.selfProfile.collectAsStateWithLifecycle()

    if (!initialized) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = CampusGreen)
        }
        return
    }

    if (selfProfile == null) {
        OnboardingScreen(onComplete = viewModel::updateSelfProfile)
        return
    }

    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val meshState by viewModel.meshUiState.collectAsStateWithLifecycle()
    val peers by viewModel.peers.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeMessages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val announcements by viewModel.announcements.collectAsStateWithLifecycle()
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val meshActivity by viewModel.meshActivity.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.toasts.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    // Automatically request BLE permissions (first launch) and start the BLE
    // mesh once per app launch so users connect without extra clicks.
    var autoStartAttempted by rememberSaveable { mutableStateOf(false) }
    val autoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val stillMissing = viewModel.missingPermissions()
        if (stillMissing.isEmpty()) {
            viewModel.startMesh()
        } else {
            viewModel.onPermissionDenied(stillMissing)
            viewModel.showToast("Allow Nearby Devices / Bluetooth permission to connect to peers")
        }
    }

    LaunchedEffect(selfProfile?.id) {
        if (!autoStartAttempted && meshState is MeshUiState.Stopped) {
            autoStartAttempted = true
            val missing = viewModel.missingPermissions()
            if (missing.isEmpty()) {
                viewModel.startMesh()
            } else {
                val toRequest = missing + viewModel.optionalPermissions()
                autoPermissionLauncher.launch(toRequest.toTypedArray())
            }
        }
    }

    val activeConversation = remember(conversations, activeConversationId) {
        conversations.firstOrNull { it.id == activeConversationId }
    }
    val connectedPeerHexIds = remember(meshState) {
        (meshState as? MeshUiState.Running)?.readyPeers?.map { it.value }?.toSet().orEmpty()
    }
    val unreadMessagesCount = remember(conversations) { conversations.count { it.unread } }
    val pendingIncomingFilesCount = remember(transfers) {
        transfers.count { it.direction == "incoming" && it.status == "waiting" }
    }

    Scaffold(
        containerColor = CampusBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (activeConversation == null) {
                Surface(color = CampusSurface) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                BrandMark()
                                Column {
                                    Text(
                                        text = "JSS Bitchat",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = CampusInk
                                    )
                                    Text(
                                        text = "${selfProfile?.campus ?: "JSSATE Bengaluru"} / ${selectedTab.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CampusMuted
                                    )
                                }
                            }

                            MeshStatusPill(
                                isRunning = meshState is MeshUiState.Running,
                                connectedCount = connectedPeerHexIds.size,
                                modifier = Modifier.clickable { viewModel.selectTab(AppTab.MESH) }
                            )
                        }
                        HorizontalDivider(color = CampusBorder)
                    }
                }
            }
        },
        bottomBar = {
            if (activeConversation == null) {
                Column {
                    HorizontalDivider(color = CampusBorder)
                    NavigationBar(containerColor = CampusSurface) {
                        AppTab.entries.forEach { tab ->
                            val badgeCount = when (tab) {
                                AppTab.MESSAGES -> unreadMessagesCount
                                AppTab.FILES -> pendingIncomingFilesCount
                                AppTab.MESH -> connectedPeerHexIds.size
                                else -> 0
                            }
                            val icon = when (tab) {
                                AppTab.MESSAGES -> Icons.Default.ChatBubbleOutline
                                AppTab.ANNOUNCEMENTS -> Icons.Default.Campaign
                                AppTab.NOTES -> Icons.Default.Description
                                AppTab.FILES -> Icons.Default.FolderOpen
                                AppTab.MESH -> Icons.Default.Bluetooth
                            }
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (badgeCount > 0) {
                                                Badge(containerColor = CampusGreen) {
                                                    Text(badgeCount.toString())
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(icon, contentDescription = tab.label)
                                    }
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = CampusGreenHighlight,
                                    selectedTextColor = CampusGreenHighlight,
                                    indicatorColor = CampusGreenSoft,
                                    unselectedIconColor = CampusMuted,
                                    unselectedTextColor = CampusMuted
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (activeConversation != null) {
                ChatThreadScreen(
                    conversation = activeConversation,
                    messages = activeMessages,
                    isBleLive = activeConversation.peerHexId != null &&
                        activeConversation.peerHexId in connectedPeerHexIds,
                    onBack = viewModel::closeConversation,
                    onSendMessage = { text, uri ->
                        viewModel.sendChatMessage(activeConversation.id, text, uri)
                    },
                    onOpenAttachment = { path ->
                        viewModel.openLocalFile(path, null)
                    },
                    onRenameConversation = { newName ->
                        viewModel.renameConversation(activeConversation.id, newName)
                    },
                    onRetryMessage = { msgId ->
                        viewModel.retryMessage(msgId)
                    }
                )
            } else {
                when (selectedTab) {
                    AppTab.MESSAGES -> ConversationListScreen(
                        conversations = conversations,
                        peers = peers,
                        connectedPeerHexIds = connectedPeerHexIds,
                        onSelectConversation = viewModel::openConversation,
                        onStartPeerChat = viewModel::openChatWithPeer,
                        onGoToMesh = { viewModel.selectTab(AppTab.MESH) }
                    )

                    AppTab.ANNOUNCEMENTS -> AnnouncementsScreen(
                        announcements = announcements,
                        onPostAnnouncement = viewModel::postAnnouncement
                    )

                    AppTab.NOTES -> NotesScreen(
                        notes = notes,
                        onShareNote = viewModel::shareNote,
                        onNoteClicked = { note ->
                            if (!note.localFilePath.isNullOrBlank()) {
                                viewModel.openLocalFile(note.localFilePath, note.mimeType)
                            } else {
                                viewModel.showToast("\"${note.title}\" saved offline (${note.sizeLabel})")
                            }
                        }
                    )

                    AppTab.FILES -> FilesScreen(
                        peers = peers,
                        transfers = transfers,
                        onInspectUris = viewModel::inspectPickedUris,
                        onSendFiles = viewModel::sendFiles,
                        onRespondTransfer = viewModel::respondToTransfer,
                        onClearHistory = viewModel::clearCompletedTransfers,
                        onOpenTransferFile = { path -> viewModel.openLocalFile(path, null) },
                        onGoToMesh = { viewModel.selectTab(AppTab.MESH) }
                    )

                    AppTab.MESH -> MeshDashboardScreen(
                        meshState = meshState,
                        selfProfile = selfProfile,
                        peers = peers,
                        meshActivity = meshActivity,
                        missingPermissions = viewModel::missingPermissions,
                        optionalPermissions = viewModel::optionalPermissions,
                        onStartMesh = viewModel::startMesh,
                        onStopMesh = viewModel::stopMesh,
                        onPermissionDenied = viewModel::onPermissionDenied,
                        onOpenPeerChat = viewModel::openChatWithPeer,
                        onUpdateProfile = viewModel::updateSelfProfile
                    )
                }
            }
        }
    }
}

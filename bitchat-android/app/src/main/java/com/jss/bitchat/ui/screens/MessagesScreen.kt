package com.jss.bitchat.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jss.bitchat.data.local.db.BitChatInitialData
import com.jss.bitchat.data.local.db.ConversationEntity
import com.jss.bitchat.data.local.db.GroupMemberItem
import com.jss.bitchat.data.local.db.MessageEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.RelayHopItem
import com.jss.bitchat.data.repository.BitChatRepository
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.components.EmptyStateBox
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusErrorText
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusLiveDot
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface
import com.jss.bitchat.ui.theme.CampusSurfaceElevated
import kotlinx.serialization.json.Json

private val relayJson = Json { ignoreUnknownKeys = true }

private enum class ConversationFilter { ALL, GROUPS, UNREAD }

@Composable
fun ConversationListScreen(
    conversations: List<ConversationEntity>,
    peers: List<PeerEntity>,
    connectedPeerHexIds: Set<String>,
    onSelectConversation: (String) -> Unit,
    onStartPeerChat: (String) -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onDeleteConversation: (String) -> Unit = {},
    onGoToMesh: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(ConversationFilter.ALL) }
    var showFindPersonDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var pendingDeleteConversation by remember { mutableStateOf<ConversationEntity?>(null) }

    val filtered = remember(conversations, searchQuery, activeFilter) {
        conversations.filter { conv ->
            val matchesFilter = when (activeFilter) {
                ConversationFilter.ALL -> true
                ConversationFilter.GROUPS -> conv.isGroup
                ConversationFilter.UNREAD -> conv.unread
            }
            val matchesQuery = searchQuery.isBlank() ||
                conv.title.contains(searchQuery, ignoreCase = true) ||
                conv.roleLabel.contains(searchQuery, ignoreCase = true) ||
                conv.lastMessagePreview.contains(searchQuery, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    val matchingPeers = remember(peers, conversations, searchQuery) {
        if (searchQuery.isBlank()) emptyList()
        else {
            val existingHexes = conversations.mapNotNull { it.peerHexId }.toSet()
            peers.filter { peer ->
                peer.peerHexId != null &&
                    peer.peerHexId !in existingHexes &&
                    (peer.fullName.contains(searchQuery, ignoreCase = true) ||
                        peer.roleLabel.contains(searchQuery, ignoreCase = true) ||
                        peer.peerHexId.contains(searchQuery, ignoreCase = true))
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search by person's name or chat...", color = CampusMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CampusMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = CampusSurface,
                        unfocusedContainerColor = CampusSurface,
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeFilter == ConversationFilter.ALL,
                        onClick = { activeFilter = ConversationFilter.ALL },
                        label = { Text("All (${conversations.size})") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CampusGreenSoft,
                            selectedLabelColor = CampusGreenHighlight
                        )
                    )
                    val groupCount = conversations.count { it.isGroup }
                    FilterChip(
                        selected = activeFilter == ConversationFilter.GROUPS,
                        onClick = { activeFilter = ConversationFilter.GROUPS },
                        label = { Text("Groups ($groupCount)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CampusGreenSoft,
                            selectedLabelColor = CampusGreenHighlight
                        )
                    )
                    val unreadCount = conversations.count { it.unread }
                    FilterChip(
                        selected = activeFilter == ConversationFilter.UNREAD,
                        onClick = { activeFilter = ConversationFilter.UNREAD },
                        label = { Text("Unread ($unreadCount)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CampusGreenSoft,
                            selectedLabelColor = CampusGreenHighlight
                        )
                    )
                }
            }

            HorizontalDivider(color = CampusBorder)

            if (filtered.isEmpty() && matchingPeers.isEmpty()) {
                EmptyStateBox(
                    title = when (activeFilter) {
                        ConversationFilter.UNREAD -> "You're all caught up"
                        ConversationFilter.GROUPS -> "No groups yet"
                        ConversationFilter.ALL -> "No matching people or chats"
                    },
                    subtitle = if (activeFilter == ConversationFilter.GROUPS) {
                        "Tap \"New group\" below to create a private encrypted group with nearby classmates."
                    } else {
                        "Start BLE Mesh on both phones so nearby classmates' names appear automatically."
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 132.dp)
                ) {
                    if (matchingPeers.isNotEmpty()) {
                        item {
                            Text(
                                text = "PEOPLE ON BLE MESH",
                                style = MaterialTheme.typography.labelSmall,
                                color = CampusGreen,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                        items(matchingPeers, key = { "peer-${it.id}" }) { peer ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { peer.peerHexId?.let(onStartPeerChat) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CampusAvatar(
                                    initials = peer.initials,
                                    colorToken = peer.avatarColor,
                                    size = 42.dp,
                                    showOnlineDot = peer.isBleConnected
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(peer.fullName, fontWeight = FontWeight.Bold, color = CampusInk)
                                    Text(
                                        text = "${peer.roleLabel} · ${peer.statusLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CampusMuted
                                    )
                                }
                                Button(
                                    onClick = { peer.peerHexId?.let(onStartPeerChat) },
                                    colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                                ) {
                                    Text("Chat")
                                }
                            }
                            HorizontalDivider(color = CampusBorder.copy(alpha = 0.5f))
                        }
                    }

                    items(filtered, key = { it.id }) { conv ->
                        val isBleLive = conv.peerHexId != null && conv.peerHexId in connectedPeerHexIds
                        ConversationRow(
                            conversation = conv,
                            isBleLive = isBleLive,
                            onClick = { onSelectConversation(conv.id) },
                            onDeleteClick = { pendingDeleteConversation = conv }
                        )
                        HorizontalDivider(
                            color = CampusBorder.copy(alpha = 0.5f),
                            modifier = Modifier.padding(start = 72.dp)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SmallFloatingActionButton(
                onClick = { showFindPersonDialog = true },
                containerColor = CampusSurfaceElevated,
                contentColor = CampusGreenHighlight
            ) {
                Icon(Icons.Default.PersonSearch, contentDescription = "Find person by name")
            }
            ExtendedFloatingActionButton(
                onClick = { showCreateGroupDialog = true },
                containerColor = CampusGreen,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { Icon(Icons.Default.GroupAdd, contentDescription = null) },
                text = { Text("New group", fontWeight = FontWeight.SemiBold) }
            )
        }
    }

    if (showFindPersonDialog) {
        FindPersonDialog(
            peers = peers,
            onDismiss = { showFindPersonDialog = false },
            onSelectPeer = { peerHex ->
                showFindPersonDialog = false
                onStartPeerChat(peerHex)
            },
            onGoToMesh = {
                showFindPersonDialog = false
                onGoToMesh()
            }
        )
    }

    if (showCreateGroupDialog) {
        CreateGroupDialog(
            peers = peers,
            connectedPeerHexIds = connectedPeerHexIds,
            onDismiss = { showCreateGroupDialog = false },
            onCreateGroup = { title, selectedHexes ->
                showCreateGroupDialog = false
                onCreateGroup(title, selectedHexes)
            },
            onGoToMesh = {
                showCreateGroupDialog = false
                onGoToMesh()
            }
        )
    }

    pendingDeleteConversation?.let { target ->
        val isBroadcast = target.id == BitChatInitialData.CAMPUS_BROADCAST_ID
        AlertDialog(
            onDismissRequest = { pendingDeleteConversation = null },
            containerColor = CampusSurface,
            title = { Text(if (isBroadcast) "Clear broadcast chat?" else "Delete chat?", color = CampusInk) },
            text = {
                Text(
                    text = if (isBroadcast) {
                        "Remove all messages in \"${target.title}\" from this phone?"
                    } else {
                        "Delete \"${target.title}\" and all its messages from this phone?"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteConversation(target.id)
                        pendingDeleteConversation = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CampusErrorText)
                ) {
                    Text(if (isBroadcast) "Clear" else "Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteConversation = null }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }
}

@Composable
private fun CreateGroupDialog(
    peers: List<PeerEntity>,
    connectedPeerHexIds: Set<String>,
    onDismiss: () -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onGoToMesh: () -> Unit
) {
    var groupName by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var selectedHexes by remember { mutableStateOf(setOf<String>()) }

    val availablePeers = remember(peers, searchQuery) {
        peers.filter { peer ->
            peer.peerHexId != null && (
                searchQuery.isBlank() ||
                    peer.fullName.contains(searchQuery, ignoreCase = true) ||
                    peer.roleLabel.contains(searchQuery, ignoreCase = true)
                )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Groups, contentDescription = null, tint = CampusGreen)
                Text("Create group", color = CampusInk)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = groupName,
                    onValueChange = { if (it.length <= 50) groupName = it },
                    label = { Text("Group name") },
                    placeholder = { Text("e.g. CSE 6th Sem Lab", color = CampusMuted) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ADD PEOPLE",
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusMuted,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (selectedHexes.isEmpty()) {
                            "0 selected"
                        } else {
                            "${selectedHexes.size} selected"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusGreenHighlight,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (peers.size > 3) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search classmates...", color = CampusMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CampusMuted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CampusGreen,
                            unfocusedBorderColor = CampusBorder
                        )
                    )
                }

                if (availablePeers.isEmpty()) {
                    Text(
                        text = if (peers.isEmpty()) {
                            "No nearby BLE peers discovered yet. You can create the group now and add people once they connect, or open Mesh to discover peers."
                        } else {
                            "No peers match \"$searchQuery\"."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                    if (peers.isEmpty()) {
                        TextButton(onClick = onGoToMesh) {
                            Text("Open Mesh tab →", color = CampusGreenHighlight)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        availablePeers.forEach { peer ->
                            val hex = peer.peerHexId ?: return@forEach
                            val checked = hex in selectedHexes
                            val isLive = hex in connectedPeerHexIds || peer.isBleConnected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (checked) CampusGreenSoft else CampusSurfaceElevated)
                                    .clickable {
                                        selectedHexes = if (checked) selectedHexes - hex else selectedHexes + hex
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedHexes = if (isChecked) selectedHexes + hex else selectedHexes - hex
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = CampusGreen)
                                )
                                CampusAvatar(
                                    initials = peer.initials,
                                    colorToken = peer.avatarColor,
                                    size = 32.dp,
                                    showOnlineDot = isLive
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = peer.fullName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CampusInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.roleLabel} · ${if (isLive) "BLE ready" else "Offline"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CampusMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreateGroup(groupName, selectedHexes.toList()) },
                enabled = groupName.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text(
                    if (selectedHexes.isEmpty()) "Create"
                    else "Create (${selectedHexes.size + 1})"
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CampusMuted)
            }
        }
    )
}

@Composable
private fun FindPersonDialog(
    peers: List<PeerEntity>,
    onDismiss: () -> Unit,
    onSelectPeer: (String) -> Unit,
    onGoToMesh: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val matched = remember(peers, query) {
        peers.filter { peer ->
            peer.peerHexId != null && (
                query.isBlank() ||
                    peer.fullName.contains(query, ignoreCase = true) ||
                    peer.roleLabel.contains(query, ignoreCase = true) ||
                    peer.peerHexId.contains(query, ignoreCase = true)
                )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text("Find person on BLE mesh", color = CampusInk) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Type a name (e.g. Sanjay)...", color = CampusMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CampusMuted) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                if (matched.isEmpty()) {
                    Text(
                        text = if (peers.isEmpty()) {
                            "No nearby BLE phones discovered yet. Open the Mesh tab on both phones and tap Start BLE Mesh."
                        } else {
                            "No discovered mesh peer matches \"$query\"."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                    if (peers.isEmpty()) {
                        TextButton(onClick = onGoToMesh) {
                            Text("Open Mesh tab →", color = CampusGreenHighlight)
                        }
                    }
                } else {
                    matched.take(8).forEach { peer ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(CampusSurfaceElevated)
                                .clickable { peer.peerHexId?.let(onSelectPeer) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CampusAvatar(
                                initials = peer.initials,
                                colorToken = peer.avatarColor,
                                size = 34.dp,
                                showOnlineDot = peer.isBleConnected
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.fullName, fontWeight = FontWeight.Bold, color = CampusInk)
                                Text(
                                    text = "${peer.roleLabel} · ${peer.statusLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CampusMuted
                                )
                            }
                            Text("Chat", color = CampusGreenHighlight, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = CampusMuted)
            }
        }
    )
}

@Composable
private fun ConversationRow(
    conversation: ConversationEntity,
    isBleLive: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CampusAvatar(
            initials = conversation.initials,
            colorToken = conversation.avatarColor,
            size = 44.dp,
            showOnlineDot = isBleLive || conversation.statusLabel.startsWith("Active")
        )

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = conversation.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (conversation.unread) FontWeight.Bold else FontWeight.SemiBold,
                        color = CampusInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (conversation.isGroup) {
                        Text(
                            text = if (conversation.id == BitChatInitialData.CAMPUS_BROADCAST_ID) {
                                "BROADCAST"
                            } else {
                                "GROUP · ${conversation.memberCount}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusGreenHighlight,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(CampusGreenSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    } else if (isBleLive) {
                        Text(
                            text = "BLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusGreenHighlight,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(CampusGreenSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = conversation.displayTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = conversation.lastMessagePreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conversation.unread) CampusInk else CampusMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (conversation.unread) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(CampusLiveDot)
                    )
                }
            }
        }

        IconButton(
            onClick = onDeleteClick,
            modifier = Modifier.size(34.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Delete chat",
                tint = CampusErrorText,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun ChatThreadScreen(
    conversation: ConversationEntity,
    messages: List<MessageEntity>,
    peers: List<PeerEntity> = emptyList(),
    connectedPeerHexIds: Set<String> = emptySet(),
    selfPeerHexId: String? = null,
    isBleLive: Boolean,
    onBack: () -> Unit,
    onSendMessage: (String, Uri?) -> Unit,
    onOpenAttachment: (String?) -> Unit = {},
    onRenameConversation: (String) -> Unit = {},
    onAddGroupMembers: (List<String>) -> Unit = {},
    onLeaveGroup: () -> Unit = {},
    onDeleteConversation: () -> Unit = {},
    onDeleteMessage: (Long) -> Unit = {},
    onRetryMessage: (Long) -> Unit = {},
    onStartVoiceCall: ((String) -> Unit)? = null
) {
    var draftText by remember { mutableStateOf("") }
    var showDetailsDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showAddMembersDialog by remember { mutableStateOf(false) }
    var showDeleteChatDialog by remember { mutableStateOf(false) }
    var pendingDeleteMessage by remember { mutableStateOf<MessageEntity?>(null) }
    val listState = rememberLazyListState()
    val isCustomGroup = conversation.isGroup && conversation.id != BitChatInitialData.CAMPUS_BROADCAST_ID
    val groupMembers = remember(conversation.memberListJson) {
        runCatching { relayJson.decodeFromString<List<GroupMemberItem>>(conversation.memberListJson) }
            .getOrDefault(emptyList())
    }

    val attachLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onSendMessage(draftText, uri)
            draftText = ""
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Chat top bar
        Surface(color = CampusSurface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = CampusInk)
                }
                CampusAvatar(
                    initials = conversation.initials,
                    colorToken = conversation.avatarColor,
                    size = 38.dp,
                    showOnlineDot = isBleLive
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = conversation.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                    Text(
                        text = when {
                            conversation.isGroup -> conversation.statusLabel
                            isBleLive -> "Bluetooth LE Mesh · Connected"
                            else -> "Offline · waiting for BLE link"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isBleLive) CampusGreenHighlight else CampusMuted
                    )
                }
                if (!conversation.isGroup && conversation.peerHexId != null && onStartVoiceCall != null) {
                    IconButton(onClick = { onStartVoiceCall(conversation.peerHexId) }) {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = "Voice call over Bluetooth",
                            tint = CampusGreen
                        )
                    }
                }
                if (isCustomGroup) {
                    IconButton(onClick = { showAddMembersDialog = true }) {
                        Icon(
                            Icons.Default.GroupAdd,
                            contentDescription = "Add people to group",
                            tint = CampusGreen
                        )
                    }
                }
                if (!conversation.isGroup || isCustomGroup) {
                    IconButton(onClick = { showRenameDialog = true }) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = if (isCustomGroup) "Rename group" else "Rename contact",
                            tint = CampusGreen
                        )
                    }
                }
                IconButton(onClick = { showDeleteChatDialog = true }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = if (conversation.id == BitChatInitialData.CAMPUS_BROADCAST_ID) "Clear chat" else "Delete chat",
                        tint = CampusErrorText
                    )
                }
                IconButton(onClick = { showDetailsDialog = true }) {
                    Icon(
                        if (isCustomGroup) Icons.Default.Groups else Icons.Default.Info,
                        contentDescription = if (isCustomGroup) "Group members & details" else "Relay path details",
                        tint = CampusMuted
                    )
                }
            }
        }
        HorizontalDivider(color = CampusBorder)

        // Relay banner
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(CampusSurface)
                    .border(1.dp, CampusBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Hub,
                    contentDescription = null,
                    tint = CampusGreen,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = conversation.relaySummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted
                )
            }
        }

        // Messages list
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                MessageItemView(
                    message = msg,
                    conversation = conversation,
                    groupMembers = groupMembers,
                    onOpenAttachment = onOpenAttachment,
                    onRetryMessage = onRetryMessage,
                    onDeleteMessage = { pendingDeleteMessage = msg }
                )
            }
        }

        // Composer
        HorizontalDivider(color = CampusBorder)
        Surface(color = CampusSurface) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = { attachLauncher.launch(arrayOf("*/*")) }
                    ) {
                        Icon(
                            imageVector = Icons.Default.AttachFile,
                            contentDescription = "Attach file",
                            tint = CampusMuted
                        )
                    }
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Write a message...", color = CampusMuted) },
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = CampusSurfaceElevated,
                            unfocusedContainerColor = CampusSurfaceElevated,
                            focusedBorderColor = CampusGreen,
                            unfocusedBorderColor = CampusBorder
                        )
                    )
                    IconButton(
                        onClick = {
                            if (draftText.isNotBlank()) {
                                onSendMessage(draftText, null)
                                draftText = ""
                            }
                        },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(CampusGreen)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send",
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Messages sync directly with nearby devices · No internet needed",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        }
    }

    if (showDetailsDialog) {
        RelayDetailsDialog(
            conversation = conversation,
            groupMembers = groupMembers,
            connectedPeerHexIds = connectedPeerHexIds,
            selfPeerHexId = selfPeerHexId,
            isCustomGroup = isCustomGroup,
            onDismiss = { showDetailsDialog = false },
            onAddMembersClick = {
                showDetailsDialog = false
                showAddMembersDialog = true
            },
            onLeaveGroup = {
                showDetailsDialog = false
                onLeaveGroup()
            }
        )
    }

    if (showAddMembersDialog && isCustomGroup) {
        val existingHexes = remember(groupMembers, selfPeerHexId) {
            (groupMembers.map { it.peerHexId } + listOfNotNull(selfPeerHexId)).toSet()
        }
        AddGroupMembersDialog(
            groupTitle = conversation.title,
            peers = peers.filter { it.peerHexId != null && it.peerHexId !in existingHexes },
            connectedPeerHexIds = connectedPeerHexIds,
            onDismiss = { showAddMembersDialog = false },
            onConfirmAdd = { selected ->
                showAddMembersDialog = false
                onAddGroupMembers(selected)
            }
        )
    }

    if (showDeleteChatDialog) {
        val isBroadcast = conversation.id == BitChatInitialData.CAMPUS_BROADCAST_ID
        AlertDialog(
            onDismissRequest = { showDeleteChatDialog = false },
            containerColor = CampusSurface,
            title = { Text(if (isBroadcast) "Clear broadcast chat?" else "Delete chat?", color = CampusInk) },
            text = {
                Text(
                    text = if (isBroadcast) {
                        "Clear all messages in \"${conversation.title}\" from this device?"
                    } else {
                        "Delete \"${conversation.title}\" and all its messages from this device?"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteChatDialog = false
                        onDeleteConversation()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CampusErrorText)
                ) {
                    Text(if (isBroadcast) "Clear" else "Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteChatDialog = false }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }

    pendingDeleteMessage?.let { msgToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMessage = null },
            containerColor = CampusSurface,
            title = { Text("Delete message?", color = CampusInk) },
            text = {
                Text(
                    text = "Remove this message from your device?",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteMessage(msgToDelete.id)
                        pendingDeleteMessage = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CampusErrorText)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMessage = null }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }

    if (showRenameDialog) {
        var editedName by remember(conversation.title) { mutableStateOf(conversation.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = CampusSurface,
            title = { Text(if (isCustomGroup) "Rename group" else "Rename contact", color = CampusInk) },
            text = {
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { if (it.length <= 50) editedName = it },
                    label = { Text(if (isCustomGroup) "Group name" else "Display name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameConversation(editedName)
                        showRenameDialog = false
                    },
                    enabled = editedName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageItemView(
    message: MessageEntity,
    conversation: ConversationEntity,
    groupMembers: List<GroupMemberItem>,
    onOpenAttachment: (String?) -> Unit,
    onRetryMessage: (Long) -> Unit,
    onDeleteMessage: () -> Unit = {}
) {
    when (message.entryType) {
        "day_divider" -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HorizontalDivider(modifier = Modifier.weight(1f), color = CampusBorder)
                Text(
                    text = message.dayLabel.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted,
                    modifier = Modifier.padding(horizontal = 10.dp)
                )
                HorizontalDivider(modifier = Modifier.weight(1f), color = CampusBorder)
            }
        }

        "relay_notice" -> {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(CampusSurface)
                        .border(1.dp, CampusBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Hub,
                        contentDescription = null,
                        tint = CampusGreen,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = message.relayLabel ?: "Relayed via nearby campus peer",
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusMuted
                    )
                }
            }
        }

        else -> {
            val isMine = message.senderId == "me"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Bottom
            ) {
                if (!isMine) {
                    val memberMatch = if (conversation.isGroup) {
                        groupMembers.firstOrNull { it.peerHexId == message.senderId }
                    } else {
                        null
                    }
                    val avatarInitials = memberMatch?.initials
                        ?: if (conversation.isGroup && !message.senderName.isNullOrBlank()) {
                            BitChatRepository.computeInitials(message.senderName)
                        } else {
                            conversation.initials
                        }
                    val avatarColor = memberMatch?.avatarColor
                        ?: if (conversation.isGroup && !message.senderId.isNullOrBlank()) {
                            BitChatRepository.avatarColorForPeer(message.senderId)
                        } else {
                            conversation.avatarColor
                        }
                    CampusAvatar(
                        initials = avatarInitials,
                        colorToken = avatarColor,
                        size = 28.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }

                Column(
                    horizontalAlignment = if (isMine) Alignment.End else Alignment.Start,
                    modifier = Modifier.widthIn(max = 290.dp)
                ) {
                    if (!isMine && !message.senderName.isNullOrBlank()) {
                        Text(
                            text = message.senderName,
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusMuted,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)
                        )
                    }

                    val bubbleShape = if (isMine) {
                        RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp)
                    } else {
                        RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp)
                    }

                    Column(
                        modifier = Modifier
                            .clip(bubbleShape)
                            .background(if (isMine) CampusGreenSoft else CampusSurfaceElevated)
                            .border(1.dp, CampusBorder, bubbleShape)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = onDeleteMessage
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (message.hasAttachment && !message.attachmentName.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.clickable(enabled = !message.attachmentLocalPath.isNullOrBlank()) {
                                    onOpenAttachment(message.attachmentLocalPath)
                                },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 34.dp, height = 38.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(CampusSurface)
                                        .border(1.dp, CampusBorder, RoundedCornerShape(6.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = message.attachmentBadge ?: "FILE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CampusGreenHighlight,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column {
                                    Text(
                                        text = message.attachmentName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CampusInk
                                    )
                                    Text(
                                        text = message.attachmentSizeLabel ?: "Saved offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CampusMuted
                                    )
                                }
                            }
                        }

                        if (!message.body.isNullOrBlank()) {
                            Text(
                                text = message.body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CampusInk
                            )
                        }
                    }

                    val canRetry = isMine && (message.deliveryStatus == "failed" || message.deliveryStatus == "queued")
                    Row(
                        modifier = Modifier
                            .padding(top = 3.dp, start = 4.dp, end = 4.dp)
                            .clickable(enabled = canRetry) { onRetryMessage(message.id) },
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = message.displayTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusMuted
                        )
                        if (isMine) {
                            val (tick, tickColor) = when (message.deliveryStatus) {
                                "delivered", "read" -> "✓✓" to CampusGreen
                                "relayed" -> "✓" to CampusGreenHighlight
                                "failed" -> "! Tap to retry" to CampusErrorText
                                else -> "… Tap to retry" to CampusMuted
                            }
                            Text(
                                text = tick,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = tickColor
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddGroupMembersDialog(
    groupTitle: String,
    peers: List<PeerEntity>,
    connectedPeerHexIds: Set<String>,
    onDismiss: () -> Unit,
    onConfirmAdd: (List<String>) -> Unit
) {
    var selectedHexes by remember { mutableStateOf(setOf<String>()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text("Add people to $groupTitle", color = CampusInk) },
        text = {
            if (peers.isEmpty()) {
                Text(
                    text = "All discovered BLE peers are already in this group. Connect more devices on the Mesh tab to add them here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    peers.forEach { peer ->
                        val hex = peer.peerHexId ?: return@forEach
                        val checked = hex in selectedHexes
                        val isLive = hex in connectedPeerHexIds || peer.isBleConnected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (checked) CampusGreenSoft else CampusSurfaceElevated)
                                .clickable {
                                    selectedHexes = if (checked) selectedHexes - hex else selectedHexes + hex
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedHexes = if (isChecked) selectedHexes + hex else selectedHexes - hex
                                },
                                colors = CheckboxDefaults.colors(checkedColor = CampusGreen)
                            )
                            CampusAvatar(
                                initials = peer.initials,
                                colorToken = peer.avatarColor,
                                size = 32.dp,
                                showOnlineDot = isLive
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.fullName, fontWeight = FontWeight.SemiBold, color = CampusInk)
                                Text(
                                    text = "${peer.roleLabel} · ${if (isLive) "BLE ready" else "Offline"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CampusMuted
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmAdd(selectedHexes.toList()) },
                enabled = selectedHexes.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text("Add (${selectedHexes.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CampusMuted)
            }
        }
    )
}

@Composable
private fun RelayDetailsDialog(
    conversation: ConversationEntity,
    groupMembers: List<GroupMemberItem>,
    connectedPeerHexIds: Set<String>,
    selfPeerHexId: String?,
    isCustomGroup: Boolean,
    onDismiss: () -> Unit,
    onAddMembersClick: () -> Unit,
    onLeaveGroup: () -> Unit
) {
    val hops = remember(conversation.relayHopsJson) {
        runCatching { relayJson.decodeFromString<List<RelayHopItem>>(conversation.relayHopsJson) }
            .getOrDefault(emptyList())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text(if (isCustomGroup) "Group details" else "Conversation details", color = CampusInk) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CampusAvatar(conversation.initials, conversation.avatarColor, size = 46.dp)
                    Column {
                        Text(conversation.title, fontWeight = FontWeight.Bold, color = CampusInk)
                        Text(conversation.statusLabel, style = MaterialTheme.typography.bodySmall, color = CampusMuted)
                    }
                }

                HorizontalDivider(color = CampusBorder)

                if (isCustomGroup) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MEMBERS (${groupMembers.size.coerceAtLeast(conversation.memberCount)})",
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusMuted,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(onClick = onAddMembersClick) {
                            Icon(
                                Icons.Default.GroupAdd,
                                contentDescription = null,
                                tint = CampusGreenHighlight,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add people", color = CampusGreenHighlight)
                        }
                    }
                    if (groupMembers.isEmpty()) {
                        Text(conversation.roleLabel, style = MaterialTheme.typography.bodySmall, color = CampusInk)
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            groupMembers.forEach { member ->
                                val isMe = member.peerHexId == selfPeerHexId
                                val isOnline = isMe || member.peerHexId in connectedPeerHexIds
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CampusAvatar(
                                        initials = member.initials,
                                        colorToken = member.avatarColor,
                                        size = 32.dp,
                                        showOnlineDot = isOnline
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isMe) "${member.fullName} (You)" else member.fullName,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CampusInk
                                        )
                                        Text(
                                            text = if (isMe) "This device" else if (isOnline) "BLE mesh ready" else "Offline · syncs on connect",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isOnline) CampusGreenHighlight else CampusMuted
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = CampusBorder)
                    OutlinedButton(
                        onClick = onLeaveGroup,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = null,
                            tint = CampusErrorText,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Leave group", color = CampusErrorText)
                    }
                } else {
                    Text(
                        text = "RELAY PATH",
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusMuted,
                        fontWeight = FontWeight.Bold
                    )
                    if (hops.isEmpty()) {
                        Text(conversation.relaySummary, style = MaterialTheme.typography.bodySmall, color = CampusInk)
                    } else {
                        hops.forEachIndexed { idx, hop ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CampusGreen
                                )
                                Text(
                                    text = if (hop.isRelay) "${hop.name} (relay)" else hop.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CampusInk
                                )
                            }
                        }
                    }

                    conversation.peerHexId?.let { hex ->
                        HorizontalDivider(color = CampusBorder)
                        Text(
                            text = "PEER ID",
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusMuted,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = hex,
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusGreenHighlight
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = CampusGreen)
            }
        }
    )
}

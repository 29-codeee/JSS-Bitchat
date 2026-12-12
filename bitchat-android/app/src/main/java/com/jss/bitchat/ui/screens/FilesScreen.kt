package com.jss.bitchat.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.jss.bitchat.data.local.db.FileTransferEntity
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.local.db.TransferFileItem
import com.jss.bitchat.data.repository.BitChatRepository
import com.jss.bitchat.data.repository.PickedLocalFile
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.components.EmptyStateBox
import com.jss.bitchat.ui.theme.CampusAmberBg
import com.jss.bitchat.ui.theme.CampusAmberText
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusErrorBg
import com.jss.bitchat.ui.theme.CampusErrorText
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface
import com.jss.bitchat.ui.theme.CampusSurfaceElevated
import kotlinx.serialization.json.Json

private val filesJsonCodec = Json { ignoreUnknownKeys = true }

@Composable
fun FilesScreen(
    peers: List<PeerEntity>,
    transfers: List<FileTransferEntity>,
    onInspectUris: (List<Uri>) -> List<PickedLocalFile>,
    onSendFiles: (peerId: String, files: List<PickedLocalFile>) -> Unit,
    onRespondTransfer: (transferId: String, accept: Boolean) -> Unit,
    onClearHistory: () -> Unit,
    onDeleteTransfer: (String) -> Unit = {},
    onOpenTransferFile: (String?) -> Unit,
    onGoToMesh: () -> Unit
) {
    var shareMode by remember { mutableStateOf("send") }
    var selectedFiles by remember { mutableStateOf<List<PickedLocalFile>>(emptyList()) }
    var pendingDeleteTransfer by remember { mutableStateOf<FileTransferEntity?>(null) }
    var selectedPeerId by remember(peers) {
        mutableStateOf(peers.firstOrNull { it.isBleConnected }?.id ?: peers.firstOrNull()?.id.orEmpty())
    }

    val multiFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedFiles = selectedFiles + onInspectUris(uris)
        }
    }

    val waitingTransfers = remember(transfers) {
        transfers.filter { it.direction == "incoming" && it.status == "waiting" }
    }
    val otherTransfers = remember(transfers) {
        transfers.filter { it.status != "waiting" }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "NEARBY, NO INTERNET NEEDED",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusGreen,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Share files",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = CampusInk
                )
                Text(
                    text = "Send photos, notes, and documents directly to classmates on your campus BLE mesh.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            }
        }

        // Send / Receive mode tabs
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ShareModeCard(
                    title = "Send files",
                    subtitle = "Share with a peer",
                    icon = Icons.Default.Upload,
                    selected = shareMode == "send",
                    badgeCount = 0,
                    onClick = { shareMode = "send" },
                    modifier = Modifier.weight(1f)
                )
                ShareModeCard(
                    title = "Receive files",
                    subtitle = "Incoming requests",
                    icon = Icons.Default.Download,
                    selected = shareMode == "receive",
                    badgeCount = waitingTransfers.size,
                    onClick = { shareMode = "receive" },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (shareMode == "send") {
            // File picker card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CampusSurface)
                        .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Choose files to send",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = CampusInk
                        )
                        if (selectedFiles.isNotEmpty()) {
                            TextButton(onClick = { selectedFiles = emptyList() }) {
                                Text("Clear all", color = CampusMuted)
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { multiFilePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null)
                        Text(" Browse device files", color = CampusInk)
                    }

                    selectedFiles.forEachIndexed { idx, file ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(CampusSurfaceElevated)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = BitChatRepository.fileExtensionBadge(file.name),
                                style = MaterialTheme.typography.labelSmall,
                                color = CampusGreenHighlight,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CampusGreenSoft)
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CampusInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = BitChatRepository.formatFileSize(file.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CampusMuted
                                )
                            }
                            IconButton(
                                onClick = {
                                    selectedFiles = selectedFiles.toMutableList().apply { removeAt(idx) }
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Remove", tint = CampusMuted)
                            }
                        }
                    }
                }
            }

            // Peer selector
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CampusSurface)
                        .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Send to nearby peer",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )

                    if (peers.none { it.isBleConnected }) {
                        Text(
                            text = "No Bluetooth LE peers connected right now. Turn on BLE Mesh on both phones first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CampusMuted
                        )
                        OutlinedButton(
                            onClick = onGoToMesh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Mesh tab to connect peers", color = CampusGreenHighlight)
                        }
                    } else {
                        peers.filter { it.isBleConnected }.forEach { peer ->
                            val isSelected = selectedPeerId == peer.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) CampusGreenSoft else CampusSurfaceElevated)
                                    .border(
                                        1.dp,
                                        if (isSelected) CampusGreen else CampusBorder,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { selectedPeerId = peer.id }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CampusAvatar(
                                    initials = peer.initials,
                                    colorToken = peer.avatarColor,
                                    size = 34.dp,
                                    showOnlineDot = peer.isBleConnected || peer.isNearby
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = peer.fullName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CampusInk
                                    )
                                    Text(
                                        text = if (peer.isBleConnected) "BLE Connected · Ready" else peer.statusLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (peer.isBleConnected) CampusGreenHighlight else CampusMuted
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = CampusGreenHighlight
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = {
                            if (selectedPeerId.isNotBlank() && selectedFiles.isNotEmpty()) {
                                onSendFiles(selectedPeerId, selectedFiles)
                                selectedFiles = emptyList()
                                shareMode = "receive"
                            }
                        },
                        enabled = selectedFiles.isNotEmpty() && selectedPeerId.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                    ) {
                        val totalSize = selectedFiles.sumOf { it.sizeBytes }
                        Text(
                            text = if (selectedFiles.isEmpty()) {
                                "Select files to send"
                            } else {
                                "Send ${selectedFiles.size} file${if (selectedFiles.size == 1) "" else "s"} (${BitChatRepository.formatFileSize(totalSize)})"
                            }
                        )
                    }
                }
            }
        } else {
            // Receive mode: Incoming requests
            if (waitingTransfers.isNotEmpty()) {
                item {
                    Text(
                        text = "Incoming requests",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                }
                items(waitingTransfers, key = { it.id }) { transfer ->
                    TransferCard(
                        transfer = transfer,
                        onAccept = { onRespondTransfer(transfer.id, true) },
                        onDecline = { onRespondTransfer(transfer.id, false) },
                        onDeleteClick = { pendingDeleteTransfer = transfer }
                    )
                }
            } else {
                item {
                    EmptyStateBox(
                        title = "Ready to receive files",
                        subtitle = "Keep the BLE mesh running. Incoming file offers from classmates will appear here."
                    )
                }
            }

            // Transfer history
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent transfers",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                    if (otherTransfers.isNotEmpty()) {
                        TextButton(onClick = onClearHistory) {
                            Text("Clear history", color = CampusMuted)
                        }
                    }
                }
            }

            if (otherTransfers.isEmpty()) {
                item {
                    Text(
                        text = "No completed transfers yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                }
            } else {
                items(otherTransfers, key = { it.id }) { transfer ->
                    TransferCard(
                        transfer = transfer,
                        onAccept = {},
                        onDecline = {},
                        onOpenFile = { onOpenTransferFile(transfer.localFilePath) },
                        onDeleteClick = { pendingDeleteTransfer = transfer }
                    )
                }
            }
        }
    }

    pendingDeleteTransfer?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTransfer = null },
            containerColor = CampusSurface,
            title = { Text("Delete shared file?", color = CampusInk) },
            text = {
                Text(
                    text = "Remove this file transfer with ${target.peerName} and any saved copy from this device?",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteTransfer(target.id)
                        pendingDeleteTransfer = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CampusErrorText)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTransfer = null }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }
}

@Composable
private fun ShareModeCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CampusGreenSoft else CampusSurface)
            .border(1.dp, if (selected) CampusGreen else CampusBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) CampusGreenHighlight else CampusMuted
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = CampusInk
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = CampusMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (badgeCount > 0) {
            Text(
                text = badgeCount.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = CampusGreenHighlight,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(CampusSurfaceElevated)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun TransferCard(
    transfer: FileTransferEntity,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onOpenFile: () -> Unit = {},
    onDeleteClick: () -> Unit = {}
) {
    val files = remember(transfer.filesJson) {
        runCatching { filesJsonCodec.decodeFromString<List<TransferFileItem>>(transfer.filesJson) }
            .getOrDefault(emptyList())
    }
    val totalSize = files.sumOf { it.sizeBytes }

    val (badgeBg, badgeFg, badgeText) = when (transfer.status) {
        "waiting" -> Triple(CampusGreenSoft, CampusGreenHighlight, "INCOMING")
        "sending" -> Triple(CampusAmberBg, CampusAmberText, "TRANSFERRING ${transfer.progress}%")
        "sent" -> Triple(CampusGreenSoft, CampusGreenHighlight, "SENT")
        "received" -> Triple(CampusGreenSoft, CampusGreenHighlight, "RECEIVED")
        else -> Triple(CampusErrorBg, CampusErrorText, "DECLINED")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CampusSurface)
            .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CampusAvatar(transfer.peerInitials, transfer.peerColor, size = 36.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(transfer.peerName, fontWeight = FontWeight.Bold, color = CampusInk)
                Text(
                    text = "${if (transfer.direction == "incoming") "From" else "To"} peer · ${transfer.displayTime}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted
                )
            }
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = badgeFg,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(badgeBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete transfer",
                    tint = CampusErrorText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        files.forEach { f ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(CampusSurfaceElevated)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = BitChatRepository.fileExtensionBadge(f.name),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = CampusGreenHighlight
                )
                Text(
                    text = f.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = BitChatRepository.formatFileSize(f.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted
                )
            }
        }

        if (transfer.status == "sending") {
            LinearProgressIndicator(
                progress = { (transfer.progress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = CampusGreen,
                trackColor = CampusSurfaceElevated
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${files.size} file${if (files.size == 1) "" else "s"} · ${BitChatRepository.formatFileSize(totalSize)}",
                style = MaterialTheme.typography.labelSmall,
                color = CampusMuted
            )

            if (transfer.status == "waiting") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDecline) {
                        Text("Decline", color = CampusMuted)
                    }
                    Button(
                        onClick = onAccept,
                        colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                    ) {
                        Text("Accept")
                    }
                }
            } else if ((transfer.status == "received" || transfer.status == "sent") && !transfer.localFilePath.isNullOrBlank()) {
                TextButton(onClick = onOpenFile) {
                    Text("Open file", color = CampusGreenHighlight)
                }
            }
        }
    }
}

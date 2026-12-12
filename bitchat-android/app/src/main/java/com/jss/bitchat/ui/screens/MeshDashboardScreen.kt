package com.jss.bitchat.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.data.local.db.PeerEntity
import com.jss.bitchat.data.repository.MeshActivityItem
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.components.SignalBarsIndicator
import com.jss.bitchat.ui.mesh.MeshUiState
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

@Composable
fun MeshDashboardScreen(
    meshState: MeshUiState,
    isBluetoothEnabled: Boolean,
    selfProfile: PeerEntity?,
    peers: List<PeerEntity>,
    meshActivity: List<MeshActivityItem>,
    missingPermissions: () -> List<String>,
    optionalPermissions: () -> List<String>,
    onStartMesh: () -> Unit,
    onStopMesh: () -> Unit,
    onPermissionDenied: (List<String>) -> Unit,
    onOpenPeerChat: (String) -> Unit,
    onCallPeer: (String) -> Unit,
    onUpdateProfile: (fullName: String, roleLabel: String, campus: String) -> Unit
) {
    val context = LocalContext.current
    var showProfileDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val stillMissing = missingPermissions()
        if (stillMissing.isEmpty()) {
            onStartMesh()
        } else {
            onPermissionDenied(stillMissing)
        }
    }

    fun requestStart() {
        val request = missingPermissions() + optionalPermissions()
        if (request.isEmpty()) {
            onStartMesh()
        } else {
            permissionLauncher.launch(request.toTypedArray())
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Profile card
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CampusSurface)
                    .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CampusAvatar(
                    initials = selfProfile?.initials ?: "ME",
                    colorToken = selfProfile?.avatarColor ?: "avatar-me",
                    size = 46.dp,
                    showOnlineDot = meshState is MeshUiState.Running
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selfProfile?.fullName ?: "Campus User",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                    Text(
                        text = "${selfProfile?.roleLabel ?: "Student"} · ${selfProfile?.campus ?: "JSSATE Bengaluru"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                }
                IconButton(onClick = { showProfileDialog = true }) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit profile", tint = CampusGreen)
                }
            }
        }

        // BLE Mesh Engine control card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (meshState is MeshUiState.Running) CampusGreenSoft else CampusSurface)
                    .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "BLUETOOTH LE MESH ENGINE",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusGreenHighlight,
                    fontWeight = FontWeight.Bold
                )

                when (meshState) {
                    MeshUiState.Stopped -> {
                        Text(
                            text = "Mesh stopped",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = CampusInk
                        )
                        Text(
                            text = "Start the BLE foreground service to advertise this phone, scan nearby devices, and relay campus messages, announcements, and notes without internet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CampusMuted
                        )
                        Button(
                            onClick = { requestStart() },
                            colors = ButtonDefaults.buttonColors(containerColor = CampusGreen),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Start BLE Mesh")
                        }
                    }

                    MeshUiState.Starting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(color = CampusGreen)
                            Text("Starting Bluetooth LE advertising & GATT server...", color = CampusInk)
                        }
                    }

                    is MeshUiState.Running -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "Mesh active",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = CampusInk
                                )
                                Text(
                                    text = "${meshState.readyPeers.size} BLE peer${if (meshState.readyPeers.size == 1) "" else "s"} connected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CampusGreenHighlight
                                )
                            }
                            SignalBarsIndicator(bars = if (meshState.readyPeers.isNotEmpty()) 5 else 3)
                        }

                        Text(
                            text = "Your 128-bit Peer ID:",
                            style = MaterialTheme.typography.labelSmall,
                            color = CampusMuted
                        )
                        Text(
                            text = meshState.localPeerId.value,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = CampusInk
                        )

                        OutlinedButton(
                            onClick = onStopMesh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Stop BLE Mesh", color = CampusInk)
                        }
                    }

                    is MeshUiState.PermissionRequired -> {
                        Text(
                            text = "Bluetooth permission required",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = CampusInk
                        )
                        Text(
                            text = "Missing: ${meshState.missing.joinToString { it.substringAfterLast('.') }}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = CampusMuted
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { requestStart() },
                                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                            ) {
                                Text("Grant Permissions")
                            }
                            TextButton(onClick = { openAppSettings(context) }) {
                                Text("App Settings", color = CampusGreenHighlight)
                            }
                        }
                    }

                    MeshUiState.BluetoothDisabled -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(CampusErrorBg)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "Bluetooth is turned off",
                                fontWeight = FontWeight.Bold,
                                color = CampusErrorText
                            )
                            Text(
                                text = "Switch on Bluetooth to discover nearby phones, chat offline, and relay multi-hop messages.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CampusErrorText
                            )
                        }
                        Button(
                            onClick = { requestStart() },
                            colors = ButtonDefaults.buttonColors(containerColor = CampusGreen),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Turn On Bluetooth")
                        }
                    }

                    is MeshUiState.Failed -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(CampusErrorBg)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "Mesh could not start",
                                fontWeight = FontWeight.Bold,
                                color = CampusErrorText
                            )
                            Text(
                                text = meshState.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = CampusErrorText
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { requestStart() },
                                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                            ) {
                                Text("Try Again")
                            }
                            TextButton(onClick = { openAppSettings(context) }) {
                                Text("App Settings", color = CampusGreenHighlight)
                            }
                        }
                    }
                }
            }
        }

        // Live BLE Connected Peers
        if (meshState is MeshUiState.Running) {
            item {
                Text(
                    text = "Live Bluetooth LE peers (${meshState.readyPeers.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = CampusInk
                )
            }
            if (meshState.readyPeers.isEmpty()) {
                item {
                    Text(
                        text = "Scanning for nearby phones running JSS BitChat...",
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                }
            } else {
                items(meshState.readyPeers.sortedBy { it.value }, key = { it.value }) { peerId: PeerId ->
                    val matched = peers.firstOrNull { it.peerHexId == peerId.value }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(CampusSurface)
                            .border(1.dp, CampusBorder, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CampusAvatar(
                            initials = matched?.initials ?: peerId.value.take(2),
                            colorToken = matched?.avatarColor ?: "avatar-maya",
                            size = 38.dp,
                            showOnlineDot = true
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = matched?.fullName ?: "Peer ${peerId.value.take(6).uppercase()}",
                                fontWeight = FontWeight.Bold,
                                color = CampusInk
                            )
                            Text(
                                text = peerId.value.take(16) + "…",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = CampusMuted
                            )
                        }
                        IconButton(onClick = { onCallPeer(peerId.value) }) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = "Call over Bluetooth",
                                tint = CampusGreen
                            )
                        }
                        Button(
                            onClick = { onOpenPeerChat(peerId.value) },
                            colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
                        ) {
                            Text("Chat")
                        }
                    }
                }
            }
        }

        // Mesh Activity Log
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Mesh telemetry log",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = CampusInk
            )
        }

        if (meshActivity.isEmpty()) {
            item {
                Text(
                    text = "Mesh routing, relay, ACK, and broadcast events will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            }
        } else {
            items(meshActivity.take(20), key = { it.id }) { event ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(CampusSurfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = event.title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = CampusGreenHighlight
                        )
                        Text(
                            text = event.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = CampusMuted
                        )
                    }
                    Text(
                        text = event.timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusMuted
                    )
                }
            }
        }
    }

    if (showProfileDialog) {
        EditProfileDialog(
            initialName = selfProfile?.fullName.orEmpty(),
            initialRole = selfProfile?.roleLabel.orEmpty(),
            initialCampus = selfProfile?.campus ?: "JSSATE Bengaluru",
            onDismiss = { showProfileDialog = false },
            onSave = { name, role, campus ->
                onUpdateProfile(name, role, campus)
                showProfileDialog = false
            }
        )
    }
}

@Composable
private fun EditProfileDialog(
    initialName: String,
    initialRole: String,
    initialCampus: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var role by remember { mutableStateOf(initialRole) }
    var campus by remember { mutableStateOf(initialCampus) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text("Your campus profile", color = CampusInk) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Full name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                OutlinedTextField(
                    value = role,
                    onValueChange = { role = it },
                    label = { Text("Department & year / role") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                OutlinedTextField(
                    value = campus,
                    onValueChange = { campus = it },
                    label = { Text("Campus") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, role, campus) },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CampusMuted)
            }
        }
    )
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        // Some customized devices do not expose app settings.
    }
}

package com.jss.bitchat.ui.mesh

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jss.bitchat.core.mesh.PeerId

@Composable
fun MeshScreen(viewModel: MeshViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Only required BLE permissions gate the start. A denied optional
        // notification permission leaves missingPermissions() empty.
        val stillMissing = viewModel.missingPermissions()
        if (stillMissing.isEmpty()) {
            viewModel.start()
        } else {
            viewModel.onPermissionDenied(stillMissing)
        }
    }

    fun requestStart() {
        val request = viewModel.missingPermissions() + viewModel.optionalPermissions()
        if (request.isEmpty()) {
            viewModel.start()
        } else {
            permissionLauncher.launch(request.toTypedArray())
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 24.dp, vertical = 32.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "JSS BitChat",
                style = MaterialTheme.typography.headlineMedium
            )
            Text(
                text = "Offline mesh networking over Bluetooth LE",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            when (val current = state) {
                MeshUiState.Stopped -> {
                    StatusCard(
                        title = "Mesh stopped",
                        body = "Start the mesh to advertise this phone and scan for nearby BitChat peers."
                    )
                    Button(onClick = { requestStart() }) {
                        Text("Start Mesh")
                    }
                }

                MeshUiState.Starting -> {
                    CircularProgressIndicator()
                    Text(
                        text = "Starting BLE mesh...",
                        style = MaterialTheme.typography.bodyLarge
                    )
                }

                is MeshUiState.Running -> {
                    RunningContent(state = current, onStop = viewModel::stop)
                }

                is MeshUiState.PermissionRequired -> {
                    PermissionContent(
                        missing = current.missing,
                        onRequest = { requestStart() },
                        onOpenSettings = { openAppSettings(context) }
                    )
                }

                MeshUiState.BluetoothDisabled -> {
                    StatusCard(
                        title = "Bluetooth is turned off",
                        body = "Turn on Bluetooth to discover nearby BitChat devices."
                    )
                    Button(onClick = { requestStart() }) {
                        Text("Turn On Bluetooth")
                    }
                }

                is MeshUiState.Failed -> {
                    StatusCard(
                        title = "Mesh could not start",
                        body = current.reason
                    )
                    Button(onClick = { requestStart() }) {
                        Text("Try Again")
                    }
                    TextButton(onClick = { openAppSettings(context) }) {
                        Text("Open App Settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun RunningContent(state: MeshUiState.Running, onStop: () -> Unit) {
    StatusCard(
        title = "Mesh running",
        body = "This phone is advertising and scanning for nearby peers. The mesh keeps running " +
            "in a foreground service, so you can leave this screen. Use the notification to stop it."
    )

    Text(
        text = "Your peer ID",
        style = MaterialTheme.typography.labelLarge
    )
    Text(
        text = state.localPeerId.value,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.Center
    )

    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "Ready peers: ${state.readyPeers.size}",
        style = MaterialTheme.typography.titleMedium
    )
    if (state.readyPeers.isEmpty()) {
        Text(
            text = "Searching for nearby peers...",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        for (peer in state.readyPeers.sortedBy { it.value }) {
            PeerRow(peer)
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    OutlinedButton(onClick = onStop) {
        Text("Stop Mesh")
    }
}

@Composable
private fun PeerRow(peer: PeerId) {
    Text(
        text = peer.value,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun PermissionContent(
    missing: List<String>,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit
) {
    StatusCard(
        title = "Bluetooth permission required",
        body = "JSS BitChat needs nearby-device access to scan, advertise, and connect. " +
            "Nothing is started until permission is granted."
    )
    Text(
        text = missing.joinToString(separator = "\n") { it.substringAfterLast('.') },
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        textAlign = TextAlign.Center
    )
    Button(onClick = onRequest) {
        Text("Grant Permissions")
    }
    TextButton(onClick = onOpenSettings) {
        Text("Open App Settings")
    }
}

@Composable
private fun StatusCard(title: String, body: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
            Text(text = body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        // Some heavily customized devices do not expose app settings.
    }
}

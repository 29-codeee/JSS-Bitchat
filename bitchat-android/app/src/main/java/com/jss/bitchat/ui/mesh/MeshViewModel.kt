package com.jss.bitchat.ui.mesh

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jss.bitchat.core.bluetooth.BlePermissions
import com.jss.bitchat.core.mesh.PeerId
import com.jss.bitchat.service.MeshForegroundService
import com.jss.bitchat.service.MeshSessionController
import com.jss.bitchat.service.MeshSessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface MeshUiState {
    data object Stopped : MeshUiState
    data object Starting : MeshUiState
    data class Running(
        val localPeerId: PeerId,
        val readyPeers: Set<PeerId>
    ) : MeshUiState

    data class PermissionRequired(val missing: List<String>) : MeshUiState
    data object BluetoothDisabled : MeshUiState
    data class Failed(val reason: String) : MeshUiState
}

/**
 * UI shell over the application-wide [MeshSessionController].
 *
 * The mesh engine lives in [MeshForegroundService], so leaving the screen does
 * not stop discovery or links. The ViewModel only maps session state and starts
 * the service after all runtime BLE permissions are granted.
 */
@HiltViewModel
class MeshViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val session: MeshSessionController
) : ViewModel() {

    private val _state = MutableStateFlow<MeshUiState>(MeshUiState.Stopped)
    val state: StateFlow<MeshUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            session.state.collect { sessionState ->
                _state.value = when (sessionState) {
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

    fun missingPermissions(): List<String> = BlePermissions.missingPermissions(context)

    /**
     * Permissions that improve the session but must not block it. On Android 13+
     * the foreground-service notification is hidden without
     * POST_NOTIFICATIONS, but the service itself still runs.
     */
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

    fun start() {
        val missing = BlePermissions.missingPermissions(context)
        if (missing.isNotEmpty()) {
            _state.value = MeshUiState.PermissionRequired(missing)
            return
        }

        _state.value = MeshUiState.Starting
        ContextCompat.startForegroundService(
            context,
            Intent(context, MeshForegroundService::class.java)
                .setAction(MeshForegroundService.ACTION_START)
        )
    }

    fun stop() {
        context.stopService(Intent(context, MeshForegroundService::class.java))
        _state.value = MeshUiState.Stopped
    }

    fun onPermissionDenied(missing: List<String>) {
        _state.value = MeshUiState.PermissionRequired(missing)
    }
}

package com.jss.bitchat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.jss.bitchat.MainActivity
import com.jss.bitchat.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Keeps the BLE mesh session alive while the app is in the background.
 *
 * The service is deliberately user-started: the UI requests permissions first,
 * then starts this service. It never starts BLE on its own during a system
 * restart. The notification exposes the session state and a Stop action.
 */
@AndroidEntryPoint
class MeshForegroundService : Service() {

    @Inject
    lateinit var session: MeshSessionController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stateJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        stateJob = serviceScope.launch {
            session.state.collect { state ->
                if (state !is MeshSessionState.Stopped) {
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // The platform requires startForeground within a few seconds.
                startForegroundCompat(buildNotification(MeshSessionState.Starting))
                serviceScope.launch {
                    if (!session.start()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }

            ACTION_STOP -> {
                serviceScope.launch { session.stop() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            else -> {
                // Restarted without an explicit user command: do not silently
                // start BLE. The user must grant permissions and press Start.
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        serviceScope.cancel()
        // A failed start has no engine to tear down; keep the failure visible so
        // the UI can explain why the service stopped instead of resetting to idle.
        runBlocking {
            if (session.state.value !is MeshSessionState.Failed) {
                session.stop()
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.mesh_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.mesh_notification_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    private fun buildNotification(state: MeshSessionState): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MeshForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = when (state) {
            MeshSessionState.Starting -> getString(R.string.mesh_notification_starting)
            is MeshSessionState.Running -> resources.getQuantityString(
                R.plurals.mesh_notification_running,
                state.readyPeers.size,
                state.readyPeers.size
            )
            is MeshSessionState.Failed -> getString(R.string.mesh_notification_failed)
            MeshSessionState.Stopped -> getString(R.string.mesh_notification_stopped)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mesh_notification)
            .setContentTitle(getString(R.string.mesh_notification_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_mesh_notification,
                getString(R.string.mesh_notification_stop),
                stopIntent
            )
            .build()
    }

    companion object {
        const val ACTION_START = "com.jss.bitchat.action.START_MESH"
        const val ACTION_STOP = "com.jss.bitchat.action.STOP_MESH"

        private const val CHANNEL_ID = "mesh_session"
        private const val NOTIFICATION_ID = 1001
    }
}

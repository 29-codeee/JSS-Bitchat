package com.jss.bitchat.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jss.bitchat.MainActivity
import com.jss.bitchat.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

data class NotificationNavigation(
    val targetTab: String,
    val conversationId: String? = null
)

/**
 * Posts Android system notifications for incoming BLE mesh messages,
 * campus announcements, and shared study notes, and routes notification taps
 * directly to the matching tab or conversation.
 */
@Singleton
class BitChatNotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val _navigationEvents = MutableSharedFlow<NotificationNavigation>(
        replay = 1,
        extraBufferCapacity = 8
    )
    val navigationEvents: SharedFlow<NotificationNavigation> = _navigationEvents.asSharedFlow()

    init {
        createChannels()
    }

    private fun createChannels() {
        val messagesChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            context.getString(R.string.messages_notification_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.messages_notification_channel_description)
            enableVibration(true)
            setShowBadge(true)
        }

        val announcementsChannel = NotificationChannel(
            CHANNEL_ANNOUNCEMENTS,
            context.getString(R.string.announcements_notification_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.announcements_notification_channel_description)
            enableVibration(true)
            setShowBadge(true)
        }

        val notesChannel = NotificationChannel(
            CHANNEL_NOTES,
            context.getString(R.string.notes_notification_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.notes_notification_channel_description)
            enableVibration(true)
            setShowBadge(true)
        }

        notificationManager.createNotificationChannels(
            listOf(messagesChannel, announcementsChannel, notesChannel)
        )
    }

    fun dispatchLaunchIntent(intent: Intent?) {
        val tab = intent?.getStringExtra(EXTRA_TARGET_TAB) ?: return
        val convId = intent.getStringExtra(EXTRA_CONVERSATION_ID)
        _navigationEvents.tryEmit(NotificationNavigation(targetTab = tab, conversationId = convId))
    }

    fun notifyIncomingMessage(
        conversationId: String,
        title: String,
        body: String
    ) {
        if (!canPostNotifications()) return
        val notificationId = 2000 + (conversationId.hashCode() and 0x0FFF)
        val pendingIntent = buildTapIntent(
            requestCode = notificationId,
            targetTab = TAB_MESSAGES,
            conversationId = conversationId
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_mesh_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()

        runCatching { notificationManager.notify(notificationId, notification) }
    }

    fun notifyIncomingAnnouncement(
        remoteId: String,
        tag: String,
        title: String,
        authorName: String,
        body: String
    ) {
        if (!canPostNotifications()) return
        val notificationId = 4000 + (remoteId.hashCode() and 0x0FFF)
        val pendingIntent = buildTapIntent(
            requestCode = notificationId,
            targetTab = TAB_ANNOUNCEMENTS
        )
        val summary = "$authorName: $body"

        val notification = NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS)
            .setSmallIcon(R.drawable.ic_mesh_notification)
            .setContentTitle("[$tag] $title")
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()

        runCatching { notificationManager.notify(notificationId, notification) }
    }

    fun notifyIncomingNote(
        remoteId: String,
        category: String,
        title: String,
        authorName: String,
        fileName: String?,
        readyOffline: Boolean
    ) {
        if (!canPostNotifications()) return
        val notificationId = 6000 + (remoteId.hashCode() and 0x0FFF)
        val pendingIntent = buildTapIntent(
            requestCode = notificationId,
            targetTab = TAB_NOTES
        )
        val body = when {
            readyOffline && !fileName.isNullOrBlank() ->
                "\"$title\" ($fileName) saved offline · Tap to open"
            !fileName.isNullOrBlank() ->
                "$authorName shared \"$title\" ($fileName) · Receiving over BLE"
            else ->
                "$authorName shared \"$title\""
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_NOTES)
            .setSmallIcon(R.drawable.ic_mesh_notification)
            .setContentTitle("Study note · $category")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()

        runCatching { notificationManager.notify(notificationId, notification) }
    }

    private fun buildTapIntent(
        requestCode: Int,
        targetTab: String,
        conversationId: String? = null
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TARGET_TAB, targetTab)
            if (conversationId != null) {
                putExtra(EXTRA_CONVERSATION_ID, conversationId)
            }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    companion object {
        const val CHANNEL_MESSAGES = "bitchat_messages"
        const val CHANNEL_ANNOUNCEMENTS = "bitchat_announcements"
        const val CHANNEL_NOTES = "bitchat_notes"

        const val EXTRA_TARGET_TAB = "extra_target_tab"
        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"

        const val TAB_MESSAGES = "messages"
        const val TAB_ANNOUNCEMENTS = "announcements"
        const val TAB_NOTES = "notes"
    }
}

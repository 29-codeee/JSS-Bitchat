package com.jss.bitchat

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.jss.bitchat.service.BitChatNotificationHelper
import com.jss.bitchat.service.MeshSessionController
import com.jss.bitchat.ui.BitChatApp
import com.jss.bitchat.ui.theme.JSSBitChatTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var meshSessionController: MeshSessionController

    @Inject
    lateinit var notificationHelper: BitChatNotificationHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationHelper.dispatchLaunchIntent(intent)
        setContent {
            JSSBitChatTheme(darkTheme = true, dynamicColor = false) {
                BitChatApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationHelper.dispatchLaunchIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        meshSessionController.setAppInForeground(true)
    }

    override fun onStop() {
        super.onStop()
        meshSessionController.setAppInForeground(false)
    }
}

package com.jss.bitchat.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jss.bitchat.core.voice.VoiceCallState
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import kotlinx.coroutines.delay
import java.util.Locale

private val CallBg = Color(0xFF0E1B14)
private val CallSurface = Color(0xFF172B20)
private val CallRed = Color(0xFFD9383A)
private val CallTextPrimary = Color(0xFFF3FAF5)
private val CallTextMuted = Color(0xFF9BB5A4)

@Composable
fun VoiceCallOverlay(
    callState: VoiceCallState,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onTogglePttMode: () -> Unit,
    onPttPressedChanged: (Boolean) -> Unit
) {
    if (callState is VoiceCallState.Idle) return

    val peerName: String
    val peerInitials: String
    val peerColor: String
    val hopsUsed: Int
    when (callState) {
        is VoiceCallState.OutgoingRinging -> {
            peerName = callState.peerName
            peerInitials = callState.peerInitials
            peerColor = callState.peerColor
            hopsUsed = 0
        }
        is VoiceCallState.IncomingRinging -> {
            peerName = callState.peerName
            peerInitials = callState.peerInitials
            peerColor = callState.peerColor
            hopsUsed = callState.hopsUsed
        }
        is VoiceCallState.Active -> {
            peerName = callState.peerName
            peerInitials = callState.peerInitials
            peerColor = callState.peerColor
            hopsUsed = callState.hopsUsed
        }
        VoiceCallState.Idle -> return
    }

    val pulseTransition = rememberInfiniteTransition(label = "callPulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    var elapsedSeconds by remember(callState) { mutableLongStateOf(0L) }
    if (callState is VoiceCallState.Active) {
        LaunchedEffect(callState.callId, callState.startedAtEpochMs) {
            while (true) {
                elapsedSeconds = ((System.currentTimeMillis() - callState.startedAtEpochMs) / 1000L)
                    .coerceAtLeast(0L)
                delay(1_000L)
            }
        }
    }

    Surface(
        color = CallBg,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top E2EE + Bluetooth Mesh badge
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(CallSurface)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = CampusGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (hopsUsed > 0) {
                            "E2EE · Multi-hop Bluetooth ($hopsUsed hop${if (hopsUsed == 1) "" else "s"})"
                        } else {
                            "End-to-End Encrypted · Offline Bluetooth"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = CallTextMuted,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Center peer avatar + name + status/timer
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val isRingingOrTalking = callState is VoiceCallState.IncomingRinging ||
                        callState is VoiceCallState.OutgoingRinging ||
                        (callState is VoiceCallState.Active && (callState.txLevel > 0.08f || callState.rxLevel > 0.08f))
                    Box(
                        modifier = Modifier
                            .size(126.dp)
                            .scale(if (isRingingOrTalking) pulseScale else 1f)
                            .clip(CircleShape)
                            .background(CampusGreen.copy(alpha = 0.22f))
                    )
                    CampusAvatar(
                        initials = peerInitials,
                        colorToken = peerColor,
                        size = 96.dp
                    )
                }

                Text(
                    text = peerName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = CallTextPrimary
                )

                val statusText = when (callState) {
                    is VoiceCallState.OutgoingRinging -> callState.statusText
                    is VoiceCallState.IncomingRinging -> "Incoming Bluetooth Voice Call"
                    is VoiceCallState.Active -> formatCallDuration(elapsedSeconds)
                    VoiceCallState.Idle -> ""
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (callState is VoiceCallState.Active) CampusGreen else CallTextMuted,
                    fontWeight = FontWeight.SemiBold
                )

                if (callState is VoiceCallState.Active) {
                    // Live TX/RX voice meter
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CallSurface)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (callState.isMuted) "Mic muted" else "Your mic",
                                style = MaterialTheme.typography.labelSmall,
                                color = CallTextMuted
                            )
                            Text(
                                text = "${callState.packetsSent} sent · ${callState.packetsReceived} recv",
                                style = MaterialTheme.typography.labelSmall,
                                color = CallTextMuted
                            )
                        }
                        LinearProgressIndicator(
                            progress = { callState.txLevel.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = CampusGreen,
                            trackColor = CallBg
                        )
                        Text(
                            text = "$peerName audio",
                            style = MaterialTheme.typography.labelSmall,
                            color = CallTextMuted
                        )
                        LinearProgressIndicator(
                            progress = { callState.rxLevel.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = Color(0xFF4CC9F0),
                            trackColor = CallBg
                        )
                    }
                }
            }

            // Bottom call controls
            when (callState) {
                is VoiceCallState.IncomingRinging -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CallRoundAction(
                            icon = Icons.Default.CallEnd,
                            label = "Decline",
                            bgColor = CallRed,
                            contentColor = Color.White,
                            sizeDp = 68,
                            onClick = onDecline
                        )
                        CallRoundAction(
                            icon = Icons.Default.Call,
                            label = "Accept",
                            bgColor = CampusGreen,
                            contentColor = Color.White,
                            sizeDp = 68,
                            onClick = onAccept
                        )
                    }
                }

                is VoiceCallState.OutgoingRinging -> {
                    CallRoundAction(
                        icon = Icons.Default.CallEnd,
                        label = "Cancel",
                        bgColor = CallRed,
                        contentColor = Color.White,
                        sizeDp = 68,
                        onClick = onEndCall
                    )
                }

                is VoiceCallState.Active -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (callState.isPttMode) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(58.dp)
                                    .clip(RoundedCornerShape(29.dp))
                                    .background(
                                        if (callState.isPttPressed) CampusGreen else CallSurface
                                    )
                                    .border(
                                        width = 1.5.dp,
                                        color = CampusGreen,
                                        shape = RoundedCornerShape(29.dp)
                                    )
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                onPttPressedChanged(true)
                                                try {
                                                    tryAwaitRelease()
                                                } finally {
                                                    onPttPressedChanged(false)
                                                }
                                            }
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = null,
                                        tint = Color.White
                                    )
                                    Text(
                                        text = if (callState.isPttPressed) "Talking… release to listen" else "Hold to Talk (Walkie Mode)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CallRoundAction(
                                icon = if (callState.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                label = if (callState.isMuted) "Unmute" else "Mute",
                                bgColor = if (callState.isMuted) Color.White else CallSurface,
                                contentColor = if (callState.isMuted) CallBg else CallTextPrimary,
                                sizeDp = 58,
                                onClick = onToggleMute
                            )
                            CallRoundAction(
                                icon = if (callState.isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                label = if (callState.isSpeakerOn) "Speaker" else "Earpiece",
                                bgColor = if (callState.isSpeakerOn) CampusGreenHighlight else CallSurface,
                                contentColor = Color.White,
                                sizeDp = 58,
                                onClick = onToggleSpeaker
                            )
                            CallRoundAction(
                                icon = if (callState.isPttMode) Icons.Default.RadioButtonChecked else Icons.Default.PhoneInTalk,
                                label = if (callState.isPttMode) "Walkie" else "Live",
                                bgColor = if (callState.isPttMode) CampusGreenHighlight else CallSurface,
                                contentColor = Color.White,
                                sizeDp = 58,
                                onClick = onTogglePttMode
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        CallRoundAction(
                            icon = Icons.Default.CallEnd,
                            label = "End Call",
                            bgColor = CallRed,
                            contentColor = Color.White,
                            sizeDp = 68,
                            onClick = onEndCall
                        )
                    }
                }

                VoiceCallState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun CallRoundAction(
    icon: ImageVector,
    label: String,
    bgColor: Color,
    contentColor: Color,
    sizeDp: Int,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(bgColor)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size((sizeDp * 0.44f).dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = CallTextMuted
        )
    }
}

private fun formatCallDuration(totalSeconds: Long): String {
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

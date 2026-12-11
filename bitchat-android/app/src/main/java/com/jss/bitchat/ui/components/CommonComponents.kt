package com.jss.bitchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jss.bitchat.ui.theme.AvatarAnikaBg
import com.jss.bitchat.ui.theme.AvatarAnikaText
import com.jss.bitchat.ui.theme.AvatarMayaBg
import com.jss.bitchat.ui.theme.AvatarMayaText
import com.jss.bitchat.ui.theme.AvatarMeBg
import com.jss.bitchat.ui.theme.AvatarMeText
import com.jss.bitchat.ui.theme.AvatarProfBg
import com.jss.bitchat.ui.theme.AvatarProfText
import com.jss.bitchat.ui.theme.AvatarRohanBg
import com.jss.bitchat.ui.theme.AvatarRohanText
import com.jss.bitchat.ui.theme.AvatarStudyBg
import com.jss.bitchat.ui.theme.AvatarStudyText
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusLiveDot
import com.jss.bitchat.ui.theme.CampusMuted

fun avatarColors(token: String): Pair<Color, Color> = when (token) {
    "avatar-maya" -> AvatarMayaBg to AvatarMayaText
    "avatar-rohan" -> AvatarRohanBg to AvatarRohanText
    "avatar-prof" -> AvatarProfBg to AvatarProfText
    "avatar-anika" -> AvatarAnikaBg to AvatarAnikaText
    "avatar-study" -> AvatarStudyBg to AvatarStudyText
    else -> AvatarMeBg to AvatarMeText
}

@Composable
fun CampusAvatar(
    initials: String,
    colorToken: String,
    size: Dp = 40.dp,
    showOnlineDot: Boolean = false
) {
    val (bg, fg) = avatarColors(colorToken)
    Box(modifier = Modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(bg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials.take(2).uppercase(),
                color = fg,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.34f).sp
            )
        }
        if (showOnlineDot) {
            Box(
                modifier = Modifier
                    .size(11.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(CampusLiveDot)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            )
        }
    }
}

@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .size(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(CampusGreen)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Bottom
    ) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 7.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White)
        )
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 13.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White)
        )
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White)
        )
    }
}

@Composable
fun MeshStatusPill(
    isRunning: Boolean,
    connectedCount: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (isRunning) CampusGreenSoft else MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, CampusBorder, RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (isRunning) CampusLiveDot else CampusMuted)
        )
        Text(
            text = if (isRunning) "Mesh · $connectedCount live" else "Mesh offline",
            style = MaterialTheme.typography.labelSmall,
            color = if (isRunning) MaterialTheme.colorScheme.onPrimaryContainer else CampusMuted,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun SignalBarsIndicator(bars: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        val heights = listOf(5.dp, 8.dp, 10.dp, 13.dp, 15.dp)
        heights.forEachIndexed { index, height ->
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = height)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (index < bars) CampusGreen else CampusBorder)
            )
        }
    }
}

@Composable
fun EmptyStateBox(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = CampusMuted,
            textAlign = TextAlign.Center
        )
    }
}

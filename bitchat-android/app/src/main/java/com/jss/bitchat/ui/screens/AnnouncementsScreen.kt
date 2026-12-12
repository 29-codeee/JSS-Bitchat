package com.jss.bitchat.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jss.bitchat.data.local.db.AnnouncementEntity
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.components.EmptyStateBox
import com.jss.bitchat.ui.theme.CampusAmberBg
import com.jss.bitchat.ui.theme.CampusAmberText
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusErrorText
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface
import com.jss.bitchat.ui.theme.CampusSurfaceElevated

private val ANNOUNCEMENT_TAGS = listOf("Campus update", "Academic", "Community")

@Composable
fun AnnouncementsScreen(
    announcements: List<AnnouncementEntity>,
    onPostAnnouncement: (tag: String, title: String, body: String) -> Unit,
    onDeleteAnnouncement: (Long) -> Unit = {}
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AnnouncementEntity?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "CAMPUS BULLETIN",
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusGreen,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Announcements",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                    Text(
                        text = "Important updates broadcast across campus — even offline via Bluetooth LE.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                }
            }

            if (announcements.isEmpty()) {
                item {
                    EmptyStateBox(
                        title = "No announcements yet",
                        subtitle = "Post an update to broadcast it to every nearby device on the mesh."
                    )
                }
            } else {
                items(announcements, key = { it.id }) { item ->
                    AnnouncementCard(
                        item = item,
                        onDeleteClick = { pendingDelete = item }
                    )
                }
            }
        }

        FloatingActionButton(
            onClick = { showCreateDialog = true },
            containerColor = CampusGreen,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = "Post announcement")
        }
    }

    if (showCreateDialog) {
        PostAnnouncementDialog(
            onDismiss = { showCreateDialog = false },
            onSubmit = { tag, title, body ->
                onPostAnnouncement(tag, title, body)
                showCreateDialog = false
            }
        )
    }

    pendingDelete?.let { ann ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = CampusSurface,
            title = { Text("Delete announcement?", color = CampusInk) },
            text = {
                Text(
                    text = "Remove \"${ann.title}\" from this device?",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteAnnouncement(ann.id)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CampusErrorText)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = CampusMuted)
                }
            }
        )
    }
}

@Composable
private fun AnnouncementCard(
    item: AnnouncementEntity,
    onDeleteClick: () -> Unit
) {
    val isAcademic = item.tag.equals("Academic", ignoreCase = true)
    val cardBg = if (item.featured) CampusGreenSoft else CampusSurface

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cardBg)
            .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.tag.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isAcademic) CampusAmberText else CampusGreenHighlight,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isAcademic) CampusAmberBg else CampusSurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            Text(
                text = item.displayDate,
                style = MaterialTheme.typography.labelSmall,
                color = CampusMuted,
                maxLines = 1
            )
            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete announcement",
                    tint = CampusErrorText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Text(
            text = item.title,
            style = if (item.featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = CampusInk
        )

        Text(
            text = item.body,
            style = MaterialTheme.typography.bodyMedium,
            color = CampusInk.copy(alpha = 0.85f)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CampusAvatar(item.authorInitials, item.authorColor, size = 26.dp)
            Text(
                text = "Posted by ${item.authorName}",
                style = MaterialTheme.typography.labelMedium,
                color = CampusMuted
            )
        }
    }
}

@Composable
private fun PostAnnouncementDialog(
    onDismiss: () -> Unit,
    onSubmit: (tag: String, title: String, body: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf(ANNOUNCEMENT_TAGS.first()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text("Post campus announcement", color = CampusInk) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Category", style = MaterialTheme.typography.labelMedium, color = CampusMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ANNOUNCEMENT_TAGS.forEach { tag ->
                        FilterChip(
                            selected = selectedTag == tag,
                            onClick = { selectedTag = tag },
                            label = { Text(tag, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CampusGreenSoft,
                                selectedLabelColor = CampusGreenHighlight
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 90) title = it },
                    label = { Text("Headline") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { if (it.length <= 500) body = it },
                    label = { Text("Details") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Saved locally and flooded to connected Bluetooth LE mesh peers.",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusMuted
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(selectedTag, title, body) },
                enabled = title.isNotBlank() && body.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text("Broadcast")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CampusMuted)
            }
        }
    )
}

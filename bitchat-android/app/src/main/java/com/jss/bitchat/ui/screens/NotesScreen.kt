package com.jss.bitchat.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jss.bitchat.data.local.db.SharedNoteEntity
import com.jss.bitchat.ui.components.CampusAvatar
import com.jss.bitchat.ui.components.EmptyStateBox
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusErrorText
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusGreenHighlight
import com.jss.bitchat.ui.theme.CampusGreenSoft
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface

private val NOTE_CATEGORIES = listOf("All notes", "Computer Science", "Biology", "Mathematics")

@Composable
fun NotesScreen(
    notes: List<SharedNoteEntity>,
    incomingProgress: Map<String, Pair<Int, Int>> = emptyMap(),
    onShareNote: (category: String, title: String, description: String, fileUri: Uri?) -> Unit,
    onDeleteNote: (Long) -> Unit = {},
    onNoteClicked: (SharedNoteEntity) -> Unit
) {
    var selectedCategory by remember { mutableStateOf("All notes") }
    var showCreateDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SharedNoteEntity?>(null) }

    val visibleNotes = remember(notes, selectedCategory) {
        if (selectedCategory == "All notes") notes else notes.filter { it.category == selectedCategory }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "KNOWLEDGE, PASSED ALONG",
                        style = MaterialTheme.typography.labelSmall,
                        color = CampusGreen,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Shared study notes",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = CampusInk
                    )
                    Text(
                        text = "Saved locally on your phone so you can study anywhere without internet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CampusMuted
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    NOTE_CATEGORIES.forEach { category ->
                        FilterChip(
                            selected = selectedCategory == category,
                            onClick = { selectedCategory = category },
                            label = { Text(category) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CampusGreenSoft,
                                selectedLabelColor = CampusGreenHighlight
                            )
                        )
                    }
                }
            }

            if (visibleNotes.isEmpty()) {
                item {
                    EmptyStateBox(
                        title = "No notes in $selectedCategory",
                        subtitle = "Tap + to share study materials with classmates over Bluetooth LE."
                    )
                }
            } else {
                items(visibleNotes, key = { it.id }) { note ->
                    NoteCard(
                        note = note,
                        chunkProgress = incomingProgress[note.remoteId],
                        onClick = { onNoteClicked(note) },
                        onDeleteClick = { pendingDelete = note }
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
            Icon(Icons.Default.Add, contentDescription = "Share study note")
        }
    }

    if (showCreateDialog) {
        ShareNoteDialog(
            onDismiss = { showCreateDialog = false },
            onSubmit = { category, title, description, uri ->
                onShareNote(category, title, description, uri)
                showCreateDialog = false
            }
        )
    }

    pendingDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = CampusSurface,
            title = { Text("Delete study note?", color = CampusInk) },
            text = {
                Text(
                    text = "Delete \"${note.title}\" and any downloaded offline file from this device?",
                    style = MaterialTheme.typography.bodySmall,
                    color = CampusMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteNote(note.id)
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
private fun NoteCard(
    note: SharedNoteEntity,
    chunkProgress: Pair<Int, Int>? = null,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CampusSurface)
            .border(1.dp, CampusBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "${note.noteType.uppercase()} · ${note.category.uppercase()}",
                style = MaterialTheme.typography.labelSmall,
                color = CampusGreen,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete note",
                    tint = CampusErrorText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (note.availableOffline) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.OfflinePin,
                    contentDescription = "Available offline",
                    tint = CampusGreenHighlight,
                    modifier = Modifier.height(14.dp)
                )
                Text(
                    text = if (!note.localFilePath.isNullOrBlank()) "Offline · Tap to open" else "Available offline",
                    style = MaterialTheme.typography.labelSmall,
                    color = CampusGreenHighlight
                )
            }
        } else if (!note.fileName.isNullOrBlank()) {
            val progressText = if (chunkProgress != null && chunkProgress.second > 0) {
                "Receiving BLE ${chunkProgress.first}/${chunkProgress.second} · Tap to retry"
            } else {
                "Receiving BLE… Tap to retry"
            }
            Text(
                text = progressText,
                style = MaterialTheme.typography.labelSmall,
                color = CampusGreenHighlight
            )
        }

        Text(
            text = note.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = CampusInk
        )

        Text(
            text = note.description,
            style = MaterialTheme.typography.bodySmall,
            color = CampusMuted
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CampusAvatar(note.authorInitials, note.authorColor, size = 24.dp)
            Text(
                text = note.authorName,
                style = MaterialTheme.typography.labelMedium,
                color = CampusInk,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${note.displayDate} · ${note.sizeLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = CampusMuted
            )
        }
    }
}

@Composable
private fun ShareNoteDialog(
    onDismiss: () -> Unit,
    onSubmit: (category: String, title: String, description: String, fileUri: Uri?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Computer Science") }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pickedUri = uri
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CampusSurface,
        title = { Text("Share study notes", color = CampusInk) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Subject", style = MaterialTheme.typography.labelMedium, color = CampusMuted)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Computer Science", "Biology", "Mathematics").forEach { subject ->
                        FilterChip(
                            selected = selectedCategory == subject,
                            onClick = { selectedCategory = subject },
                            label = { Text(subject, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CampusGreenSoft,
                                selectedLabelColor = CampusGreenHighlight
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 80) title = it },
                    label = { Text("Note title") },
                    placeholder = { Text("e.g. Lecture 06 — Operating Systems") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { if (it.length <= 240) description = it },
                    label = { Text("Short description") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CampusGreen,
                        unfocusedBorderColor = CampusBorder
                    )
                )
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("application/pdf", "text/*", "*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = null)
                    Text(
                        text = if (pickedUri != null) " File attached ✓ (tap to change)" else " Attach PDF or document (optional)",
                        color = CampusInk
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(selectedCategory, title, description, pickedUri) },
                enabled = title.isNotBlank() && description.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text("Share note")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CampusMuted)
            }
        }
    )
}

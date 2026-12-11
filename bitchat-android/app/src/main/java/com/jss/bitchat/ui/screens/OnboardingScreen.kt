package com.jss.bitchat.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import com.jss.bitchat.ui.components.BrandMark
import com.jss.bitchat.ui.theme.CampusBg
import com.jss.bitchat.ui.theme.CampusBorder
import com.jss.bitchat.ui.theme.CampusGreen
import com.jss.bitchat.ui.theme.CampusInk
import com.jss.bitchat.ui.theme.CampusMuted
import com.jss.bitchat.ui.theme.CampusSurface

@Composable
fun OnboardingScreen(
    onComplete: (fullName: String, roleLabel: String, campus: String) -> Unit
) {
    var fullName by remember { mutableStateOf("") }
    var roleLabel by remember { mutableStateOf("") }
    var campus by remember { mutableStateOf("JSSATE Bengaluru") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CampusBg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(16.dp))
                .background(CampusSurface)
                .border(1.dp, CampusBorder, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            BrandMark()
            Text(
                text = "Welcome to JSS BitChat",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = CampusInk
            )
            Text(
                text = "Set up your campus profile to message, share announcements, and exchange notes offline over Bluetooth Low Energy.",
                style = MaterialTheme.typography.bodySmall,
                color = CampusMuted
            )

            Spacer(modifier = Modifier.height(4.dp))

            OutlinedTextField(
                value = fullName,
                onValueChange = { fullName = it },
                label = { Text("Your full name") },
                placeholder = { Text("e.g. Shreya R") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CampusGreen,
                    unfocusedBorderColor = CampusBorder
                )
            )

            OutlinedTextField(
                value = roleLabel,
                onValueChange = { roleLabel = it },
                label = { Text("Department & year / role") },
                placeholder = { Text("e.g. Computer Science · Year 3") },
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

            Spacer(modifier = Modifier.height(6.dp))

            Button(
                onClick = { onComplete(fullName, roleLabel, campus) },
                enabled = fullName.trim().isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = CampusGreen)
            ) {
                Text("Continue to Campus Mesh")
            }

            Text(
                text = "Stored only on your device · No phone number or internet required.",
                style = MaterialTheme.typography.labelSmall,
                color = CampusMuted
            )
        }
    }
}

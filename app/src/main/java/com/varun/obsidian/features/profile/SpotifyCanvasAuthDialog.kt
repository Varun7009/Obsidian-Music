package com.varun.obsidian.features.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.LightModalStyle
import com.varun.obsidian.core.components.lightModalTextFieldColors
import com.varun.obsidian.theme.ObsidianChrome

import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.data.local.UserPreferencesManager

@Composable
fun SpotifyCanvasAuthDialog(
    userPreferencesManager: UserPreferencesManager,
    onDismiss: () -> Unit
) {
    var tokenInput by remember { mutableStateOf(userPreferencesManager.spotifySpdcToken) }
    var autoHideInput by remember { mutableStateOf(userPreferencesManager.spotifyCanvasAutoHide) }

    ObsidianDialog(
        useLightThemePalette = true,
        onDismissRequest = onDismiss,
        containerColor = Color.Black,
        borderColor = Color.White.copy(alpha = 0.10f),
        title = "Spotify Canvas Setup",
        confirmText = "Save",
        dismissText = "Cancel",
        scrollableContent = true,
        onConfirm = {
            userPreferencesManager.spotifySpdcToken = tokenInput.trim()
            userPreferencesManager.spotifyCanvasAutoHide = autoHideInput
            onDismiss()
        },
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                // Setup Instructions Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ObsidianChrome.neutral(Color(0xFF141417), LightModalStyle.disabled))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "1. Sign in at open.spotify.com in a web browser.\n2. Open Developer Tools, then Application > Cookies.\n3. Copy the value of the sp_dc cookie.\n4. Paste it into the box below.",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                        color = ObsidianChrome.neutral(Color(0xFF8E95A5), LightModalStyle.supporting)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // sp_dc cookie input
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    placeholder = { Text("Paste sp_dc cookie here", color = ObsidianChrome.neutral(Color(0xFF6B7280), LightModalStyle.quiet)) },
                    label = { Text("sp_dc token", color = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting)) },
                    singleLine = true,
                    colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White.copy(alpha = 0.5f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
                        cursorColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                // 5-Second Inactivity Auto-Hide Toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ObsidianChrome.neutral(Color(0xFF141417), LightModalStyle.disabled))
                        .clickable { autoHideInput = !autoHideInput }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Auto-hide controls after 5 seconds",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    ObsidianSwitch(
                        checked = autoHideInput,
                        onCheckedChange = { autoHideInput = it },
                        activeColor = ObsidianChrome.neutral(Color.White, LightModalStyle.selected)
                    )
                }

                if (userPreferencesManager.spotifySpdcToken.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    TextButton(
                        onClick = {
                            userPreferencesManager.spotifySpdcToken = ""
                            tokenInput = ""
                            onDismiss()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(
                            text = "Disconnect / Clear Token",
                            color = ObsidianChrome.neutral(Color(0xFFFF5252), LightModalStyle.destructive),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    )
}

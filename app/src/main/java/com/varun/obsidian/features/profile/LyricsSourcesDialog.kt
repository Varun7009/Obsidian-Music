package com.varun.obsidian.features.profile

import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.core.components.LightModalStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.ObsidianDialog
import com.varun.obsidian.core.components.ObsidianSwitch
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.music.lyrics.LyricsSource

@Composable
fun LyricsSourcesDialog(
    userPreferencesManager: UserPreferencesManager,
    onDismiss: () -> Unit
) {
    var selectedSources by remember { mutableStateOf(userPreferencesManager.lyricsSources) }
    var orderedSources by remember {
        mutableStateOf(
            LyricsSource.ordered(
                userPreferencesManager.lyricsSourceOrder.mapNotNull { LyricsSource.fromName(it) }
            )
        )
    }
    var prioritizeSyllable by remember { mutableStateOf(userPreferencesManager.prioritizeSyllableSync) }

    ObsidianDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
        borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
        title = "Lyrics sources",
        confirmText = "Done",
        dismissText = "Cancel",
        onConfirm = {
            userPreferencesManager.lyricsSources = selectedSources
            userPreferencesManager.lyricsSourceOrder = orderedSources.map { it.name }
            userPreferencesManager.prioritizeSyllableSync = prioritizeSyllable
            onDismiss()
        },
        modifier = Modifier.fillMaxWidth(0.92f),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                // Syllable sync toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (prioritizeSyllable) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else ObsidianChrome.neutral(Color(0xFF141417), LightModalStyle.field))
                        .clickable { prioritizeSyllable = !prioritizeSyllable }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Prioritize word-by-word sync",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    ObsidianSwitch(
                        checked = prioritizeSyllable,
                        onCheckedChange = { prioritizeSyllable = it },
                        activeColor = ObsidianChrome.neutral(Color.White, LightModalStyle.selected)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Reorderable and selectable list of sources
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 340.dp)
                ) {
                    itemsIndexed(orderedSources, key = { _, src -> src.name }) { index, source ->
                        val isChecked = source.name in selectedSources

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isChecked) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                                .clickable {
                                    selectedSources = if (isChecked) {
                                        selectedSources - source.name
                                    } else {
                                        selectedSources + source.name
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Checkbox indicator
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isChecked) ObsidianChrome.neutral(Color.White, LightModalStyle.selected) else Color.Transparent)
                                    .then(
                                        if (!isChecked) Modifier.background(ObsidianChrome.neutral(Color.White.copy(alpha = 0.15f), LightModalStyle.fieldBorder.copy(alpha = 0.24f))) else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isChecked) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = ObsidianChrome.neutral(Color.Black, LightModalStyle.onSelected),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            // Source Info
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = source.label,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isChecked) ObsidianChrome.neutral(Color.White, LightModalStyle.title) else ObsidianChrome.neutral(Color(0xFF6B7280), LightModalStyle.quiet),
                                    modifier = Modifier.weight(1f, fill = false),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (source.wordSynced) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(ObsidianChrome.neutral(Color(0xFF3B82F6).copy(alpha = 0.25f), LightModalStyle.selected.copy(alpha = 0.12f)))
                                            .padding(horizontal = 5.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "WORD SYNC",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ObsidianChrome.neutral(Color(0xFF60A5FA), LightModalStyle.selected),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            // Reorder Arrows
                            Row {
                                IconButton(
                                    onClick = {
                                        if (index > 0) {
                                            val mutable = orderedSources.toMutableList()
                                            val item = mutable.removeAt(index)
                                            mutable.add(index - 1, item)
                                            orderedSources = mutable
                                        }
                                    },
                                    enabled = index > 0,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.KeyboardArrowUp,
                                        contentDescription = "Move up",
                                        tint = if (index > 0) ObsidianChrome.neutral(Color.White, LightModalStyle.title) else ObsidianChrome.neutral(Color.White.copy(alpha = 0.15f), LightModalStyle.quiet.copy(alpha = 0.40f))
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (index < orderedSources.lastIndex) {
                                            val mutable = orderedSources.toMutableList()
                                            val item = mutable.removeAt(index)
                                            mutable.add(index + 1, item)
                                            orderedSources = mutable
                                        }
                                    },
                                    enabled = index < orderedSources.lastIndex,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "Move down",
                                        tint = if (index < orderedSources.lastIndex) ObsidianChrome.neutral(Color.White, LightModalStyle.title) else ObsidianChrome.neutral(Color.White.copy(alpha = 0.15f), LightModalStyle.quiet.copy(alpha = 0.40f))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    )
}

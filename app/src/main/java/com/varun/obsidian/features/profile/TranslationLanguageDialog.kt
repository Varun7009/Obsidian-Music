package com.varun.obsidian.features.profile

import com.varun.obsidian.core.components.lightModalTextFieldColors
import com.varun.obsidian.theme.ObsidianChrome
import com.varun.obsidian.core.components.LightModalStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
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
import com.varun.obsidian.core.data.local.UserPreferencesManager
import com.varun.obsidian.core.music.lyrics.TRANSLATION_LANGUAGES
import com.varun.obsidian.core.music.lyrics.translationLanguageName
import java.util.Locale

@Composable
fun TranslationLanguageDialog(
    userPreferencesManager: UserPreferencesManager,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val selectedCode = userPreferencesManager.translationLanguage
    val appLocale = Locale.getDefault()

    val namedLanguages = remember(appLocale) {
        TRANSLATION_LANGUAGES.map { it to translationLanguageName(it.code, appLocale) }
    }

    val filtered = remember(namedLanguages, query) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            namedLanguages
        } else {
            namedLanguages.filter { (lang, name) ->
                name.contains(needle, ignoreCase = true) || lang.fallbackName.contains(needle, ignoreCase = true)
            }
        }
    }

    ObsidianDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianChrome.neutral(Color.Black, LightModalStyle.surface),
        borderColor = ObsidianChrome.neutral(Color.White.copy(alpha = 0.10f), LightModalStyle.border),
        title = "Translation language",
        showButtons = false,
        modifier = Modifier.fillMaxWidth(0.92f),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {

                // Search field
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search languages", color = ObsidianChrome.neutral(Color(0xFF6B7280), LightModalStyle.quiet)) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = ObsidianChrome.neutral(Color(0xFF9CA3AF), LightModalStyle.supporting))
                    },
                    singleLine = true,
                    colors = if (ObsidianChrome.lightMode) lightModalTextFieldColors() else OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White.copy(alpha = 0.5f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.15f),
                        cursorColor = Color.White
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 350.dp)
                ) {
                    // Default Option: Follows app language
                    if (query.isBlank() || "app language".contains(query.trim(), ignoreCase = true)) {
                        item(key = "default_app_language") {
                            val isSelected = selectedCode.isBlank()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                                    .clickable {
                                        userPreferencesManager.translationLanguage = ""
                                        onDismiss()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "App language",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, LightModalStyle.selected), modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }

                    items(filtered, key = { it.first.code }) { (lang, localizedName) ->
                        val isSelected = selectedCode.equals(lang.code, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) ObsidianChrome.neutral(Color(0xFF222226), LightModalStyle.disabled) else Color.Transparent)
                                .clickable {
                                    userPreferencesManager.translationLanguage = lang.code
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = localizedName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = ObsidianChrome.neutral(Color.White, LightModalStyle.title),
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = ObsidianChrome.neutral(Color.White, LightModalStyle.selected), modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    )
}

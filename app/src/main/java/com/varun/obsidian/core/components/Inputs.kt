package com.varun.obsidian.core.components

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import com.varun.obsidian.features.search.VoiceSearchState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.varun.obsidian.theme.ObsidianMotion

@Composable
fun ObsidianSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit = {},
    onVoiceSearchClick: () -> Unit = {},
    onClearClick: () -> Unit = {},
    voiceSearchState: VoiceSearchState = VoiceSearchState.Idle,
    voiceAmplitude: Float = 0f,
    onFocusChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }

    val backgroundColor by animateColorAsState(
        targetValue = if (isFocused) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
        animationSpec = androidx.compose.animation.core.tween(200),
        label = "search_bg"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(CircleShape)
            .background(backgroundColor)
            .lightChromeOutline(CircleShape, emphasized = isFocused)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                focusRequester.requestFocus()
            }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = "Search",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )

        Spacer(modifier = Modifier.width(12.dp))

        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                onSearch(query)
                focusManager.clearFocus()
            }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { 
                    isFocused = it.isFocused 
                    onFocusChange(it.isFocused)
                },
            decorationBox = { innerTextField ->
                Box {
                    if (query.isEmpty()) {
                        AnimatedContent(
                            targetState = voiceSearchState,
                            transitionSpec = {
                                fadeIn(tween(200)) togetherWith fadeOut(tween(200))
                            },
                            label = "hint_text_morph"
                        ) { state ->
                            val textToDisplay = when (state) {
                                is VoiceSearchState.Listening -> {
                                    if (state.partialText.isNotBlank()) state.partialText else "Listening..."
                                }
                                is VoiceSearchState.Processing -> "Processing..."
                                is VoiceSearchState.Error -> "Didn't catch that, try again..."
                                else -> "Search Music, Artists, Albums..."
                            }
                            Text(
                                text = textToDisplay,
                                style = MaterialTheme.typography.bodyMedium,
                                color = when (state) {
                                    is VoiceSearchState.Listening -> MaterialTheme.colorScheme.primary
                                    is VoiceSearchState.Error -> Color(0xFFF87171)
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    innerTextField()
                }
            }
        )

        AnimatedContent(
            targetState = query.isNotEmpty() || voiceSearchState is VoiceSearchState.Processing || voiceSearchState is VoiceSearchState.Success,
            label = "trailing_icon_morph"
        ) { isClearOrProcessing ->
            if (isClearOrProcessing) {
                if (voiceSearchState is VoiceSearchState.Processing) {
                    Box(modifier = Modifier.padding(8.dp)) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Clear,
                        contentDescription = "Clear",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable { onClearClick() }
                            .padding(4.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(com.varun.obsidian.theme.ObsidianChrome.neutral(MaterialTheme.colorScheme.primary, com.varun.obsidian.theme.ObsidianChrome.lightRaised))
                        .lightChromeOutline(CircleShape)
                        .tapHapticClickable { onVoiceSearchClick() },
                    contentAlignment = Alignment.Center
                ) {
                    if (voiceSearchState is VoiceSearchState.Listening) {
                        val rippleScale by animateFloatAsState(
                            targetValue = 1f + (voiceAmplitude * 0.8f),
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessLow
                            ),
                            label = "ripple_scale"
                        )
                        
                        val rippleAlpha by animateFloatAsState(
                            targetValue = 0.5f - (voiceAmplitude * 0.3f),
                            animationSpec = tween(150),
                            label = "ripple_alpha"
                        )
            
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .scale(rippleScale)
                                .clip(CircleShape)
                                .background(com.varun.obsidian.theme.ObsidianChrome.neutral(MaterialTheme.colorScheme.onPrimary, com.varun.obsidian.theme.ObsidianChrome.lightInk).copy(alpha = rippleAlpha.coerceIn(0f, 1f)))
                        )
                    }

                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = "Voice Search",
                        tint = com.varun.obsidian.theme.ObsidianChrome.neutral(MaterialTheme.colorScheme.onPrimary, com.varun.obsidian.theme.ObsidianChrome.lightInk),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onVoiceSearchClick: () -> Unit = {},
    onClearClick: () -> Unit = {},
    voiceSearchState: VoiceSearchState = VoiceSearchState.Idle,
    voiceAmplitude: Float = 0f,
    modifier: Modifier = Modifier,
    placeholder: String = "Search Music, Artists, Albums"
) {
    ObsidianSearchBar(
        query = query,
        onQueryChange = onQueryChange,
        onVoiceSearchClick = onVoiceSearchClick,
        onClearClick = onClearClick,
        voiceSearchState = voiceSearchState,
        voiceAmplitude = voiceAmplitude,
        modifier = modifier
    )
}

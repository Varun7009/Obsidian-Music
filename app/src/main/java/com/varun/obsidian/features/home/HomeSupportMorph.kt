package com.varun.obsidian.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.MorphingDialogOverlay
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.features.supporters.BuyMeACoffeeLogo
import com.varun.obsidian.features.supporters.SupportDeveloperActions
import com.varun.obsidian.theme.obsidian

@Composable
internal fun HomeSupportMorph(topPadding: Dp, endPadding: Dp) {
    var isExpanded by remember { mutableStateOf(false) }
    val dismiss = { isExpanded = false }

    // Intentionally use the original bell shell: same anchor, bounds, blur and transition.
    MorphingDialogOverlay(
        isExpanded = isExpanded,
        onDismissRequest = dismiss,
        collapsedPaddingTop = topPadding,
        collapsedPaddingEnd = endPadding,
        panelColor = MaterialTheme.obsidian.bgSurfaceElevated.copy(alpha = 0.97f),
        collapsedContent = {
            Box(
                modifier = Modifier.size(42.dp).clip(CircleShape)
                    .background(homeHeaderControlSurface)
                    .semantics { contentDescription = "Support developer" }
                    .obsidianClickable { if (!isExpanded) isExpanded = true },
                contentAlignment = Alignment.Center,
            ) {
                BuyMeACoffeeLogo(tint = homeHeaderInk, modifier = Modifier.size(24.dp))
            }
        },
        expandedContent = {
            val config = LocalConfiguration.current
            val landscape = config.screenWidthDp > config.screenHeightDp
            val maxModalH = if (landscape) (config.screenHeightDp * 0.82f).dp.coerceAtLeast(220.dp) else 400.dp
            val maxListH = if (landscape) (maxModalH - 88.dp).coerceAtLeast(120.dp) else 340.dp
            Column(
                modifier = Modifier
                    .width(if (landscape) minOf((config.screenWidthDp * 0.65f).dp, 420.dp) else 320.dp)
                    .heightIn(max = maxModalH)
                    .wrapContentHeight()
                    .padding(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Support Developer",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
                        color = MaterialTheme.obsidian.textPrimary,
                    )
                    Box(
                        modifier = Modifier.size(34.dp).clip(CircleShape)
                            .background(MaterialTheme.obsidian.textPrimary.copy(alpha = 0.08f))
                            .obsidianClickable(onClick = dismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close, contentDescription = "Close",
                            tint = MaterialTheme.obsidian.textPrimary, modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                SupportDeveloperActions(
                    onDismiss = dismiss,
                    modifier = Modifier.fillMaxWidth().heightIn(max = maxListH).verticalScroll(rememberScrollState()),
                )
            }
        },
    )
}

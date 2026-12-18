package com.varun.obsidian.features.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.MorphingDialogOverlay
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.core.notifications.Notification
import com.varun.obsidian.core.notifications.NotificationManager
import dev.chrisbanes.haze.HazeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotificationMorphingBox(
    hazeState: HazeState?,
    topPadding: androidx.compose.ui.unit.Dp,
    endPadding: androidx.compose.ui.unit.Dp,
    isHistoryOpen: Boolean = false
) {
    var isExpanded by remember { mutableStateOf(false) }
    val notifications by NotificationManager.notifications.collectAsStateWithLifecycle()
    val hasUnread by remember { derivedStateOf { notifications.any { !it.isRead } } }
    val context = androidx.compose.ui.platform.LocalContext.current

    // Scoped refresh worker: cancelled automatically when this composable leaves composition.
    val notificationScope = rememberCoroutineScope()

    MorphingDialogOverlay(
        isExpanded          = isExpanded,
        onDismissRequest    = { isExpanded = false },
        collapsedPaddingTop = topPadding,
        collapsedPaddingEnd = endPadding,
        panelColor          = Color(0xFF16161E).copy(alpha = 0.97f),
        collapsedContent = {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF18181B))
                    .obsidianClickable {
                        if (!isHistoryOpen && !isExpanded) {
                            isExpanded = true
                            NotificationManager.markAllAsRead()
                            // Refresh-on-open (replaces the removed 15s in-app poller)
                            notificationScope.launch(Dispatchers.IO) {
                                NotificationManager.syncNotifications(context)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Notifications,
                    contentDescription = "Notifications",
                    tint               = Color.White,
                    modifier           = Modifier.size(24.dp)
                )
                if (hasUnread) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFF4081))
                            .align(Alignment.TopEnd)
                    )
                }
            }
        },
        expandedContent = {
            val config = androidx.compose.ui.platform.LocalConfiguration.current
            val isLandscape = config.screenWidthDp > config.screenHeightDp
            val maxModalH = if (isLandscape) (config.screenHeightDp * 0.82f).dp.coerceAtLeast(220.dp) else 400.dp
            val maxListH = if (isLandscape) (maxModalH - 88.dp).coerceAtLeast(120.dp) else 340.dp
            // Strictly constrained: max 340dp wide, landscape-safe height — no fillMaxSize.
            Column(
                modifier = Modifier
                    .width(if (isLandscape) minOf((config.screenWidthDp * 0.65f).dp, 420.dp) else 320.dp)
                    .heightIn(max = maxModalH)
                    .wrapContentHeight()
                    .padding(20.dp)
            ) {
                Row(
                    modifier            = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment   = Alignment.CenterVertically
                ) {
                    Text(
                        text  = "Notifications",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize   = 20.sp
                        ),
                        color = Color.White
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .obsidianClickable { isExpanded = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint               = Color.White,
                            modifier           = Modifier.size(16.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (notifications.isEmpty()) {
                    Box(
                        modifier         = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("No new notifications", color = Color.Gray)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxListH)
                    ) {
                        items(notifications.size, key = { idx -> notifications[idx].id }) { index ->
                            NotificationItem(notifications[index])
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun NotificationItem(notification: Notification) {
    val formattedDate = remember(notification.timestamp) {
        SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(notification.timestamp))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = notification.subject,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            fontSize = 14.sp
        )
        if (!notification.body.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = notification.body,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFB4BCD0),
                fontSize = 12.5.sp
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = formattedDate,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF7B8499),
            fontSize = 11.sp
        )
    }
}

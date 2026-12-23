package com.varun.obsidian.features.profile

import com.varun.obsidian.theme.obsidian
import com.varun.obsidian.theme.ObsidianChrome

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.varun.obsidian.R
import com.varun.obsidian.core.components.pressableScale
import com.varun.obsidian.core.components.tapHapticClickable
import com.varun.obsidian.core.data.local.UserAccountManager
import com.varun.obsidian.core.utils.AppDiagnosticManager
import com.varun.obsidian.core.utils.animatedStatusBarsPadding
import com.varun.obsidian.core.utils.landscapeSafeHorizontalPadding
import com.varun.obsidian.theme.SectionHeadingFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AboutScreen(
    onNavigateBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") userAccountManager: UserAccountManager? = null
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val appVersionName = remember {
        val name = com.varun.obsidian.BuildConfig.VERSION_NAME
        if (name.startsWith("v", ignoreCase = true)) name.substring(1) else name
    }

    val appVersionCode = com.varun.obsidian.BuildConfig.VERSION_CODE

    var showLogPopup by remember { mutableStateOf(false) }
    var logStatus by remember { mutableStateOf("Generating diagnostic report...") }
    var isDone by remember { mutableStateOf(false) }

    if (showLogPopup) {
        Dialog(
            onDismissRequest = {},
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .safeDrawingPadding()
                    .fillMaxWidth(0.82f)
                    .widthIn(max = 420.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(ObsidianChrome.background)
                    .border(1.dp, ObsidianChrome.ink.copy(alpha = 0.10f), RoundedCornerShape(24.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    AnimatedContent(targetState = isDone, label = "LogState") { done ->
                        if (done) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Done",
                                tint = ObsidianChrome.neutral(Color(0xFF34D399), Color(0xFF13765D)),
                                modifier = Modifier.size(48.dp)
                            )
                        } else {
                            CircularProgressIndicator(
                                color = ObsidianChrome.ink,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = logStatus,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = ObsidianChrome.ink,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.obsidian.bgCanvas)
            .animatedStatusBarsPadding()
            .landscapeSafeHorizontalPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
        ) {
            Spacer(modifier = Modifier.height(54.dp))

            Text(
                text = "About Us",
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontFamily = SectionHeadingFontFamily,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                ),
                color = ObsidianChrome.ink
            )

            Spacer(modifier = Modifier.height(28.dp))

            // Minimal app identity
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF141417)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                        contentDescription = "App Icon",
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(1.5f),
                        contentScale = ContentScale.Crop
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column {
                    Text(
                        text = "Obsidian",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp
                        ),
                        color = ObsidianChrome.ink
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Version $appVersionName · Build $appVersionCode",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = Color(0xFF8E95A5)
                    )
                }
            }

            Spacer(modifier = Modifier.height(36.dp))

            Text(
                text = "DEVELOPER",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = SectionHeadingFontFamily,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = Color(0xFF71717A)
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressableScale(0.985f, hapticsEnabled = false)
                    .tapHapticClickable { uriHandler.openUri("https://github.com/Varun7009") }
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = "https://github.com/varun7009.png",
                    contentDescription = "Varun7009 Avatar",
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Varun7009",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp
                        ),
                        color = ObsidianChrome.ink
                    )
                    Text(
                        text = "GitHub",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = Color(0xFF8E95A5)
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Open GitHub",
                    tint = Color(0xFF8E95A5),
                    modifier = Modifier.size(20.dp)
                )
            }

            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f))

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = "PROJECT",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = SectionHeadingFontFamily,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = Color(0xFF71717A)
            )

            Spacer(modifier = Modifier.height(6.dp))

            AboutActionRow(
                icon = Icons.Rounded.Star,
                title = "Star on GitHub",
                onClick = { uriHandler.openUri("https://github.com/Varun7009/Obsidian-Music") }
            )

            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f))

            AboutActionRow(
                icon = Icons.AutoMirrored.Rounded.Send,
                title = "Help Us to Improve",
                onClick = { uriHandler.openUri("https://t.me/obsidianmusichelp") }
            )

            HorizontalDivider(color = ObsidianChrome.ink.copy(alpha = 0.06f))

            AboutActionRow(
                icon = Icons.Rounded.Download,
                title = "Download App Logs",
                onClick = {
                    showLogPopup = true
                    logStatus = "Generating diagnostic report..."
                    isDone = false

                    coroutineScope.launch(Dispatchers.IO) {
                        try {
                            withContext(Dispatchers.Main) {
                                logStatus = "Saving report to Downloads..."
                            }
                            val savedLocation = AppDiagnosticManager.saveDiagnosticReportToDownloads(context)
                            withContext(Dispatchers.Main) {
                                logStatus = "Saved to $savedLocation"
                                isDone = true
                                delay(2200)
                                showLogPopup = false
                            }
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) {
                                logStatus = "Failed to save logs: ${e.message ?: "Unknown error"}"
                                delay(3000)
                                showLogPopup = false
                            }
                        }
                    }
                }
            )

            Spacer(modifier = Modifier.height(48.dp))
        }

        // Floating back arrow only (no background, no outline, no header bar)
        IconButton(
            onClick = onNavigateBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 10.dp, top = 6.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                tint = ObsidianChrome.ink,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun AboutActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressableScale(0.985f, hapticsEnabled = false)
            .tapHapticClickable(onClick = onClick)
            .padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ObsidianChrome.ink,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 15.5.sp
            ),
            color = ObsidianChrome.ink,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Color(0xFF8E95A5),
            modifier = Modifier.size(20.dp)
        )
    }
}
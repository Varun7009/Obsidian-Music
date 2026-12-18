package com.varun.obsidian.features.supporters

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.theme.SectionHeadingFontFamily
import kotlin.math.abs
import kotlin.math.roundToInt

private val BmcYellow = Color(0xFFFFDD00)
private val SupportPillBackground = Color(0xFF191A1D)

internal object SupportDeveloperConfig {
    const val BUY_ME_A_COFFEE_URL = "https://buymeacoffee.com/varun7009"
    const val DEVELOPER_UPI_ID = "varunpanchal709@pingpay"
    const val DEVELOPER_UPI_URI =
        "upi://pay?pa=varunpanchal709@pingpay&pn=Varun%20Panchal&tn=Support%20Obsidian%20Music&cu=INR"
}

/**
 * Crisp coffee-cup mark drawn cleanly in Canvas with zero bitmap overhead.
 */
@Composable
fun BuyMeACoffeeLogo(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(
            width = (minOf(w, h) * 0.09f).coerceAtLeast(1.2f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        val cupPath = Path().apply {
            moveTo(w * 0.20f, h * 0.34f)
            lineTo(w * 0.72f, h * 0.34f)
            lineTo(w * 0.65f, h * 0.80f)
            quadraticTo(w * 0.46f, h * 0.90f, w * 0.27f, h * 0.80f)
            close()
        }
        drawPath(cupPath, color = tint, style = stroke)

        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.16f, h * 0.24f),
            size = Size(w * 0.60f, h * 0.10f),
            cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
        )

        val handlePath = Path().apply {
            moveTo(w * 0.72f, h * 0.42f)
            cubicTo(w * 0.92f, h * 0.42f, w * 0.92f, h * 0.66f, w * 0.69f, h * 0.66f)
        }
        drawPath(handlePath, color = tint, style = stroke)

        val steam1 = Path().apply {
            moveTo(w * 0.36f, h * 0.16f)
            quadraticTo(w * 0.32f, h * 0.10f, w * 0.38f, h * 0.05f)
        }
        val steam2 = Path().apply {
            moveTo(w * 0.54f, h * 0.16f)
            quadraticTo(w * 0.50f, h * 0.10f, w * 0.56f, h * 0.05f)
        }
        drawPath(steam1, color = tint, style = stroke)
        drawPath(steam2, color = tint, style = stroke)
    }
}

@Composable
fun SupportDeveloperPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    pillAlpha: Float = 1f,
    onPositioned: (LayoutCoordinates) -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = pillAlpha > 0.5f,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .onGloballyPositioned(onPositioned)
                    .graphicsLayer { alpha = pillAlpha }
                    .clip(RoundedCornerShape(50))
                    .background(SupportPillBackground)
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                SupportPillFace()
            }
        }
    }
}

@Composable
private fun SupportPillFace(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BuyMeACoffeeLogo(
            tint = BmcYellow.copy(alpha = 0.8f),
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = "Support",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = Color.White.copy(alpha = 0.9f),
            maxLines = 1,
        )
    }
}

@Composable
fun SupportDeveloperHostOverlay(
    visible: Boolean,
    sourceRect: Rect?,
    onDismiss: () -> Unit,
    onOverlayVisibleChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val morphProgress = remember { Animatable(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            morphProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 310f),
            )
        } else {
            morphProgress.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 380f),
            )
        }
    }

    val isOverlayVisible = visible || morphProgress.value > 0.002f
    LaunchedEffect(isOverlayVisible) {
        onOverlayVisibleChange(isOverlayVisible)
    }
    if (!isOverlayVisible) return

    BackHandler(enabled = visible, onBack = onDismiss)

    SupportDeveloperMorphOverlay(
        progressProvider = { morphProgress.value },
        sourceRect = sourceRect,
        onDismiss = onDismiss,
        onUpiClick = {
            onDismiss()
            val upiIntent = Intent(Intent.ACTION_VIEW, Uri.parse(SupportDeveloperConfig.DEVELOPER_UPI_URI))
            try {
                context.startActivity(Intent.createChooser(upiIntent, "Pay with UPI"))
            } catch (_: Exception) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("UPI ID", SupportDeveloperConfig.DEVELOPER_UPI_ID))
                Toast.makeText(
                    context,
                    "No UPI app found. Copied ${SupportDeveloperConfig.DEVELOPER_UPI_ID}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        },
        onBuyMeACoffeeClick = {
            onDismiss()
            uriHandler.openUri(SupportDeveloperConfig.BUY_ME_A_COFFEE_URL)
        },
    )
}

@Composable
private fun SupportDeveloperMorphOverlay(
    progressProvider: () -> Float,
    sourceRect: Rect?,
    onDismiss: () -> Unit,
    onUpiClick: () -> Unit,
    onBuyMeACoffeeClick: () -> Unit,
) {
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val overlayW = constraints.maxWidth.toFloat()
        val overlayH = constraints.maxHeight.toFloat()
        val horizontalPadPx = with(density) { 24.dp.roundToPx() }
        val targetW = (constraints.maxWidth - horizontalPadPx * 2).coerceAtLeast(1)
        var targetH by remember(targetW) { mutableStateOf(with(density) { 290.dp.toPx() }) }

        val p = progressProvider().coerceIn(0f, 1f)
        val fallbackPillW = with(density) { 86.dp.toPx() }
        val fallbackPillH = with(density) { 30.dp.toPx() }
        val fallbackInset = with(density) { 20.dp.toPx() }
        val fallbackLeft = if (LocalLayoutDirection.current == LayoutDirection.Ltr) {
            fallbackInset
        } else {
            overlayW - fallbackInset - fallbackPillW
        }
        val fallbackTop = with(density) { 66.dp.toPx() }
        val source = sourceRect ?: Rect(
            left = fallbackLeft,
            top = fallbackTop,
            right = fallbackLeft + fallbackPillW,
            bottom = fallbackTop + fallbackPillH,
        )

        val targetCx = overlayW / 2f
        val targetCy = overlayH / 2f
        val curW = lerp(source.width, targetW.toFloat(), p).coerceAtLeast(1f)
        val curH = lerp(source.height, targetH, p).coerceAtLeast(1f)
        val curCx = lerp(source.center.x, targetCx, p)
        val curCy = lerp(source.center.y, targetCy, p)
        val curLeft = curCx - curW / 2f
        val curTop = curCy - curH / 2f
        val curCornerDp = with(density) {
            lerp(source.height / 2f, with(density) { 28.dp.toPx() }, p).coerceAtLeast(0f).toDp()
        }
        val morphShape = RoundedCornerShape(curCornerDp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = p }
                .background(Color(0xFF14151B).copy(alpha = 0.72f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = p > 0.25f,
                    onClick = onDismiss,
                )
        )

        Box(
            modifier = Modifier
                .absoluteOffset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                .size(
                    width = with(density) { curW.toDp() },
                    height = with(density) { curH.toDp() },
                )
                .clip(morphShape)
                .background(androidx.compose.ui.graphics.lerp(SupportPillBackground, Color.Black, p))
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.08f),
                    shape = morphShape,
                )
        ) {
            val pillFaceAlpha = (1f - (p / 0.34f)).coerceIn(0f, 1f)
            if (pillFaceAlpha > 0.01f) {
                SupportPillFace(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer { alpha = pillFaceAlpha },
                )
            }

            val contentScale = lerp(0.58f, 1f, p)
            val contentAlpha = ((p - 0.18f) / 0.56f).coerceIn(0f, 1f)
            Layout(
                content = {
                    SupportDeveloperPopupContent(
                        onDismiss = onDismiss,
                        onUpiClick = onUpiClick,
                        onBuyMeACoffeeClick = onBuyMeACoffeeClick,
                        modifier = Modifier.onSizeChanged { sz ->
                            val mh = sz.height.toFloat()
                            if (abs(targetH - mh) > 1f) {
                                targetH = mh
                            }
                        },
                    )
                },
                modifier = Modifier.graphicsLayer {
                    scaleX = contentScale
                    scaleY = contentScale
                    alpha = contentAlpha
                },
            ) { measurables, _ ->
                val placeable = measurables.first().measure(
                    Constraints(minWidth = targetW, maxWidth = targetW)
                )
                val cw = curW.roundToInt().coerceAtLeast(1)
                val ch = curH.roundToInt().coerceAtLeast(1)
                layout(cw, ch) {
                    placeable.place(
                        ((cw - placeable.width) / 2f).roundToInt(),
                        ((ch - placeable.height) / 2f).roundToInt(),
                    )
                }
            }
        }
    }
}

@Composable
private fun SupportDeveloperPopupContent(
    onDismiss: () -> Unit,
    onUpiClick: () -> Unit,
    onBuyMeACoffeeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Support Developer",
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = SectionHeadingFontFamily,
                fontWeight = FontWeight.Black,
                fontSize = 21.sp,
            ),
            color = Color.White,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Choose how you'd like to support Obsidian Music",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
            color = Color(0xFFCBD5E1),
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black)
                .obsidianClickable(onClick = onUpiClick)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2563EB)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "UPI",
                    color = Color.White,
                    fontWeight = FontWeight.Black,
                    fontSize = 12.sp,
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Pay via UPI",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.5.sp,
                    ),
                    color = Color.White,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = SupportDeveloperConfig.DEVELOPER_UPI_ID,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black)
                .obsidianClickable(onClick = onBuyMeACoffeeClick)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(BmcYellow),
                contentAlignment = Alignment.Center,
            ) {
                BuyMeACoffeeLogo(
                    tint = Color.Black,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Buy Me a Coffee",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.5.sp,
                    ),
                    color = Color.White,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "buymeacoffee.com/varun7009",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF14151A))
                .obsidianClickable(onClick = onDismiss)
                .padding(horizontal = 26.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Close",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color(0xFFE2E8F0),
            )
        }
    }
}

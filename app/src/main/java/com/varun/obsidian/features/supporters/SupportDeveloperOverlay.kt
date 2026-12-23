package com.varun.obsidian.features.supporters

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varun.obsidian.core.components.obsidianClickable
import com.varun.obsidian.theme.obsidian

private val BmcYellow = Color(0xFFFFDD00)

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
internal fun SupportDeveloperActions(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val onUpiClick: () -> Unit = {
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
    }
    val onBuyMeACoffeeClick: () -> Unit = {
            onDismiss()
            uriHandler.openUri(SupportDeveloperConfig.BUY_ME_A_COFFEE_URL)
        }
    Column(modifier = modifier) {
        Text(
            "Choose how you'd like to support Obsidian Music",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.obsidian.textSecondary,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.obsidian.bgSurface)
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
                    color = MaterialTheme.obsidian.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = SupportDeveloperConfig.DEVELOPER_UPI_ID,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = MaterialTheme.obsidian.textSecondary,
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
                .background(MaterialTheme.obsidian.bgSurface)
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
                    color = MaterialTheme.obsidian.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "buymeacoffee.com/varun7009",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = MaterialTheme.obsidian.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

    }
}

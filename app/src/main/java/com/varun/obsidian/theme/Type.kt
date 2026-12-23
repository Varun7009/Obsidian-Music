package com.varun.obsidian.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Typography
import com.varun.obsidian.R

// One app font. Different roles use size and weight, not a different font family.
val ObsidianSansFontFamily = FontFamily(
    Font(R.font.obsidian_sans, FontWeight.Normal),
    Font(R.font.obsidian_sans, FontWeight.Medium),
    Font(R.font.obsidian_sans, FontWeight.SemiBold),
    Font(R.font.obsidian_sans, FontWeight.Bold),
    Font(R.font.obsidian_sans, FontWeight.Black)
)
val ObsidianRoundedFontFamily = ObsidianSansFontFamily
val ObsidianDisplayFontFamily = ObsidianSansFontFamily
val SectionHeadingFontFamily = ObsidianSansFontFamily
val DisplayFontFamily = ObsidianSansFontFamily
val BodyFontFamily = ObsidianSansFontFamily

private fun appStyle(size: Int, line: Int, weight: FontWeight, tracking: Float = 0f) = TextStyle(
    fontFamily = ObsidianSansFontFamily, fontSize = size.sp, lineHeight = line.sp,
    fontWeight = weight, letterSpacing = tracking.sp
)

val ObsidianTypography = Typography(
    displayLarge = appStyle(28, 36, FontWeight.Bold, -0.5f),
    displayMedium = appStyle(28, 36, FontWeight.Bold, -0.5f),
    displaySmall = appStyle(28, 36, FontWeight.Bold, -0.5f),
    headlineLarge = appStyle(28, 36, FontWeight.Bold, -0.5f),
    headlineMedium = appStyle(28, 36, FontWeight.Bold, -0.5f),
    headlineSmall = appStyle(20, 28, FontWeight.SemiBold),
    titleLarge = appStyle(20, 28, FontWeight.SemiBold),
    titleMedium = appStyle(16, 20, FontWeight.Medium),
    titleSmall = appStyle(15, 20, FontWeight.Medium),
    bodyLarge = appStyle(16, 24, FontWeight.Medium),
    bodyMedium = appStyle(15, 20, FontWeight.Medium),
    bodySmall = appStyle(13, 16, FontWeight.Normal),
    labelLarge = appStyle(15, 20, FontWeight.Medium),
    labelMedium = appStyle(13, 16, FontWeight.Medium),
    labelSmall = appStyle(13, 16, FontWeight.Normal),
)

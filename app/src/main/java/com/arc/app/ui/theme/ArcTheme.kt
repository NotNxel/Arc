package com.arc.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Monochrome palette. [Signal] is the single accent, used only for the "live" dot. */
object ArcColors {
    val Base = Color(0xFF09090B)
    val Raised = Color(0xFF111113)
    val Border = Color(0xFF27272A)
    val Ink = Color(0xFFFAFAFA)
    val Muted = Color(0xFF8A8A93)
    val Dim = Color(0xFF3F3F46)
    val DotOff = Color(0xFF1B1B1F)
    val Signal = Color(0xFFD71921)
}

object ArcType {
    /** Uppercase technical labels: "REELS", "15M USED TODAY". */
    val label = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 1.6.sp,
        lineHeight = 14.sp,
    )
    val value = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        letterSpacing = 0.8.sp,
        lineHeight = 16.sp,
    )
    val body = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    )
}

@Composable
fun ArcTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = ArcColors.Ink,
        onPrimary = ArcColors.Base,
        secondary = ArcColors.Muted,
        onSecondary = ArcColors.Base,
        background = ArcColors.Base,
        onBackground = ArcColors.Ink,
        surface = ArcColors.Base,
        onSurface = ArcColors.Ink,
        surfaceVariant = ArcColors.Raised,
        onSurfaceVariant = ArcColors.Muted,
        outline = ArcColors.Border,
        outlineVariant = ArcColors.Border,
        error = ArcColors.Signal,
    )
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(bodyMedium = ArcType.body, bodySmall = ArcType.body.copy(fontSize = 12.sp)),
        content = content,
    )
}

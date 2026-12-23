package com.vishal.sfxeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object StudioColors {
    val BgObsidian = Color(0xFF0B0810)
    val SurfaceElevated = Color(0xFF140F1C)
    val CardGlass = Color(0xFF1C1427)
    val CardHighlight = Color(0xFF251A34)
    val BorderSubtle = Color(0xFF342547)

    val NeonPink = Color(0xFFFF4FA3)
    val NeonPinkSoft = Color(0xFFFF8BC5)
    val ElectricCyan = Color(0xFF4BE3FF)
    val Lavender = Color(0xFFB892FF)
    val AmberWarn = Color(0xFFFFB84D)
    val DangerRed = Color(0xFFFF5C7A)
    val SuccessGreen = Color(0xFF4ADE80)

    val TextPrimary = Color(0xFFF9F4FA)
    val TextSecondary = Color(0xFFB9A8C9)
    val TextDim = Color(0xFF837196)
}

@Composable
fun StudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = StudioColors.NeonPink,
            onPrimary = Color(0xFF1D0713),
            secondary = StudioColors.ElectricCyan,
            onSecondary = Color(0xFF041D24),
            tertiary = StudioColors.Lavender,
            background = StudioColors.BgObsidian,
            onBackground = StudioColors.TextPrimary,
            surface = StudioColors.SurfaceElevated,
            onSurface = StudioColors.TextPrimary,
            surfaceVariant = StudioColors.CardGlass,
            onSurfaceVariant = StudioColors.TextSecondary,
            outline = StudioColors.BorderSubtle
        ),
        content = content
    )
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

fun formatTimeSec(ms: Long): String {
    val sec = ms / 1000.0
    return String.format(java.util.Locale.US, "%.2fs", sec)
}

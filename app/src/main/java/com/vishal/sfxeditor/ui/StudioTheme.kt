package com.vishal.sfxeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Apple VisionOS / iOS 3D Liquid-Glass Glossy Design System for VISHU.
 * Features deep midnight-sapphire obsidian surfaces, realistic top specular glass highlights,
 * luminous bevel borders, and elevated 3D glossy pills/cards.
 */
object StudioColors {
    val BgObsidian = Color(0xFF060913)
    val BgMidnightTop = Color(0xFF0E1629)
    val SurfaceElevated = Color(0xFF111827)
    val CardGlass = Color(0xFF161E31)
    val CardGlassTop = Color(0xFF232E47)
    val CardHighlight = Color(0xFF1E2A45)
    val BorderSubtle = Color(0xFF2E3C5C)

    // Apple iOS / VisionOS Luminous Accents
    val NeonPink = Color(0xFF0A84FF)        // Apple Sapphire Blue primary
    val NeonPinkSoft = Color(0xFF64D2FF)    // Apple Ice Cyan highlight
    val ElectricCyan = Color(0xFF5AC8FA)    // Apple Sky Liquid Glass
    val Lavender = Color(0xFFBF5AF2)        // Apple Iris Glow
    val AmberWarn = Color(0xFFFFD60A)       // Apple Gold Amber
    val DangerRed = Color(0xFFFF453A)       // Apple System Red
    val SuccessGreen = Color(0xFF30D158)    // Apple System Green

    val TextPrimary = Color(0xFFF5F8FF)
    val TextSecondary = Color(0xFFA8B5CF)
    val TextDim = Color(0xFF6E7D9B)

    val GlassTopSheen = Color(0x38FFFFFF)
    val GlassRimBright = Color(0x4DFFFFFF)
    val GlassRimFaint = Color(0x14FFFFFF)
}

@Composable
fun StudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = StudioColors.NeonPink,
            onPrimary = Color.White,
            secondary = StudioColors.ElectricCyan,
            onSecondary = Color(0xFF041824),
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

/**
 * Apple-style 3D Glossy Liquid-Glass Card with top specular sheen, luminous bevel border, and depth shadow.
 */
@Composable
fun Glossy3DCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    accentBorder: Color = StudioColors.GlassRimBright,
    elevated: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val bgBrush = Brush.verticalGradient(
        colors = if (elevated) {
            listOf(Color(0xFF2B3857), Color(0xFF182238), Color(0xFF101726))
        } else {
            listOf(Color(0xFF202A42), Color(0xFF141B2D), Color(0xFF0D1320))
        }
    )
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            accentBorder,
            StudioColors.GlassRimFaint,
            accentBorder.copy(alpha = 0.25f)
        )
    )

    val baseMod = modifier
        .shadow(
            elevation = if (elevated) 14.dp else 8.dp,
            shape = shape,
            spotColor = StudioColors.NeonPink.copy(alpha = 0.28f),
            ambientColor = Color.Black.copy(alpha = 0.65f)
        )
        .clip(shape)
        .background(bgBrush)
        .border(1.dp, borderBrush, shape)
        .drawBehind {
            // Crisp Apple Aqua/VisionOS top specular gloss reflection
            val glossHeight = (size.height * 0.38f).coerceAtMost(46f)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0x28FFFFFF), Color.Transparent),
                    startY = 0f,
                    endY = glossHeight
                ),
                topLeft = Offset(2f, 1f),
                size = Size(size.width - 4f, glossHeight),
                cornerRadius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx())
            )
        }

    val clickableMod = if (onClick != null) baseMod.clickable { onClick() } else baseMod

    Column(
        modifier = clickableMod,
        content = content
    )
}

/**
 * Raised Apple-style 3D Glossy Pill Button with liquid-glass top shine.
 */
@Composable
fun Glossy3DButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentStart: Color = Color(0xFF2997FF),
    accentEnd: Color = Color(0xFF0055D4)
) {
    val shape = RoundedCornerShape(16.dp)
    val brush = if (enabled) {
        Brush.verticalGradient(listOf(accentStart, accentEnd))
    } else {
        Brush.verticalGradient(listOf(Color(0xFF2B3345), Color(0xFF1D2330)))
    }
    Box(
        modifier = modifier
            .shadow(
                elevation = if (enabled) 10.dp else 2.dp,
                shape = shape,
                spotColor = accentStart.copy(alpha = 0.55f)
            )
            .clip(shape)
            .background(brush)
            .border(
                1.dp,
                Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x18FFFFFF))),
                shape
            )
            .drawBehind {
                if (enabled) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0x45FFFFFF), Color.Transparent),
                            startY = 0f,
                            endY = size.height * 0.52f
                        ),
                        topLeft = Offset(2f, 1f),
                        size = Size(size.width - 4f, size.height * 0.52f),
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx())
                    )
                }
            }
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else StudioColors.TextDim,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
    }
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
            .background(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0.24f), color.copy(alpha = 0.10f))
                )
            )
            .border(1.dp, color.copy(alpha = 0.48f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp)
    )
}

fun formatTimeSec(ms: Long): String {
    val sec = ms / 1000.0
    return String.format(Locale.US, "%.2fs", sec)
}

fun formatTimecode(ms: Long, fps: Double, frameMode: Boolean): String {
    if (!frameMode) return formatTimeSec(ms)
    val safeFps = fps.coerceAtLeast(1.0)
    val totalFrames = ((ms / 1000.0) * safeFps).toLong()
    val frames = (totalFrames % safeFps.toLong().coerceAtLeast(1L)).toInt()
    val totalSec = ms / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d:%02df", mins, secs, frames)
}

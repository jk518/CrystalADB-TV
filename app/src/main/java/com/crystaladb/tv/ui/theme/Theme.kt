package com.crystaladb.tv.ui.theme

import androidx.compose.foundation.layout.PaddingValues

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class GlassColors(
    val dark: Boolean,
    val pageBg: Color,
    val ink: Color,
    val secondary: Color,
    val accent: Color,
    val accent2: Color,
    val card: Color,
    val cardStrong: Color,
    val cardStroke: Color,
    val softFill: Color,
    val danger: Color,
    val warning: Color,
    val success: Color
)

private val LightGlass = GlassColors(
    dark = false,
    pageBg = Color(0xFFF2F6FF),
    ink = Color(0xFF152238),
    secondary = Color(0xFF58677E),
    accent = Color(0xFF2F6BFF),
    accent2 = Color(0xFF00AFCB),
    card = Color(0xC4FFFFFF),
    cardStrong = Color(0xEEFFFFFF),
    cardStroke = Color(0xBFFFFFFF),
    softFill = Color(0x14FFFFFF),
    danger = Color(0xFFE5484D),
    warning = Color(0xFFE07A00),
    success = Color(0xFF0B9B6C)
)

private val DarkGlass = GlassColors(
    dark = true,
    pageBg = Color(0xFF0B1326),
    ink = Color(0xFFF1F5FF),
    secondary = Color(0xFFB2C0D8),
    accent = Color(0xFF6E9BFF),
    accent2 = Color(0xFF3AD6E8),
    card = Color(0x38FFFFFF),
    cardStrong = Color(0x552B3B58),
    cardStroke = Color(0x3DFFFFFF),
    softFill = Color(0x14FFFFFF),
    danger = Color(0xFFFF7078),
    warning = Color(0xFFFFB648),
    success = Color(0xFF4EDDB0)
)

val LocalGlassColors = staticCompositionLocalOf { LightGlass }

@Composable
fun CrystalTheme(darkTheme: Boolean = false, content: @Composable () -> Unit) {
    val g = if (darkTheme) DarkGlass else LightGlass
    val cs = if (darkTheme) darkColorScheme(
        primary = g.accent, secondary = g.accent2, background = g.pageBg, surface = g.cardStrong,
        onBackground = g.ink, onSurface = g.ink, error = g.danger
    ) else lightColorScheme(
        primary = g.accent, secondary = g.accent2, background = g.pageBg, surface = g.cardStrong,
        onBackground = g.ink, onSurface = g.ink, error = g.danger
    )
    CompositionLocalProvider(LocalGlassColors provides g) {
        MaterialTheme(colorScheme = cs, content = content)
    }
}

@Composable
fun LiquidBackground(dark: Boolean, modifier: Modifier = Modifier) {
    val base = if (dark) Color(0xFF0B1326) else Color(0xFFF2F6FF)
    val orb1 = if (dark) Color(0x553B82F6) else Color(0x7CA8D8FF)
    val orb2 = if (dark) Color(0x332DD4BF) else Color(0x669DECE2)
    val orb3 = if (dark) Color(0x558B5CF6) else Color(0x66D6C4FF)
    val orb4 = if (dark) Color(0x30F59E0B) else Color(0x80FFE0B8)
    Box(modifier.fillMaxSize().background(base)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            drawCircle(Brush.radialGradient(listOf(orb1, Color.Transparent), Offset(w * 0.1f, h * 0.12f), w * 0.85f), w * 0.85f, Offset(w * 0.1f, h * 0.12f))
            drawCircle(Brush.radialGradient(listOf(orb2, Color.Transparent), Offset(w * 0.95f, h * 0.28f), w * 0.8f), w * 0.8f, Offset(w * 0.95f, h * 0.28f))
            drawCircle(Brush.radialGradient(listOf(orb3, Color.Transparent), Offset(w * 0.15f, h * 0.82f), w * 0.9f), w * 0.9f, Offset(w * 0.15f, h * 0.82f))
            drawCircle(Brush.radialGradient(listOf(orb4, Color.Transparent), Offset(w * 0.92f, h * 0.88f), w * 0.65f), w * 0.65f, Offset(w * 0.92f, h * 0.88f))
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 26.dp,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val g = LocalGlassColors.current
    val shape = RoundedCornerShape(radius)
    val m = modifier
        .then(if (g.dark) Modifier else Modifier.shadow(6.dp, shape, ambientColor = Color(0x14203048), spotColor = Color(0x2E203048)))
        .clip(shape)
        .background(g.cardStrong, shape)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .border(1.dp, g.cardStroke, shape)
        .padding(contentPadding)
    Column(modifier = m, content = content)
}

@Composable
fun GlassPill(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    accentColor: Color? = null
) {
    val g = LocalGlassColors.current
    val ac = accentColor ?: g.accent
    val pillShape = RoundedCornerShape(50)
    val fg = if (selected) Color.White else (if (accentColor != null) ac else g.ink)
    val boxModifier = modifier
        .then(if (selected) Modifier.shadow(6.dp, pillShape, ambientColor = ac.copy(alpha = 0.18f), spotColor = ac.copy(alpha = 0.38f)) else Modifier)
        .clip(pillShape)
        .then(
            if (selected) Modifier.background(Brush.horizontalGradient(listOf(ac, g.accent2)), pillShape)
            else Modifier.background(ac.copy(alpha = if (g.dark) 0.18f else 0.09f), pillShape)
        )
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .border(1.dp, if (selected) Color.Transparent else ac.copy(alpha = if (g.dark) 0.42f else 0.26f), pillShape)
    Box(modifier = boxModifier) {
        Text(
            text = text,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
        )
    }
}

@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false
) {
    val g = LocalGlassColors.current
    val shape = RoundedCornerShape(18.dp)
    val brush = if (!enabled) Brush.linearGradient(listOf(Color.Gray.copy(alpha = 0.35f), Color.Gray.copy(alpha = 0.3f)))
    else if (danger) Brush.horizontalGradient(listOf(Color(0xFFFF6B6B), Color(0xFFE5484D)))
    else Brush.horizontalGradient(listOf(g.accent, g.accent2))
    val shadowColor = if (danger) Color(0xFFE5484D) else g.accent
    val shadowMod = if (enabled) Modifier.shadow(9.dp, shape, ambientColor = shadowColor.copy(alpha = 0.16f), spotColor = shadowColor.copy(alpha = 0.34f)) else Modifier
    Box(
        modifier = modifier.then(shadowMod).clip(shape).background(brush).clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
}

@Composable
fun SectionHeader(title: String, subtitle: String = "", modifier: Modifier = Modifier) {
    val g = LocalGlassColors.current
    Column(modifier.padding(bottom = 10.dp)) {
        Text(title, color = g.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (subtitle.isNotBlank()) Text(subtitle, color = g.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
fun BrandBadge(short: String, colorHex: String, size: Dp = 50.dp) {
    val base = runCatching { Color(android.graphics.Color.parseColor(colorHex)) }.getOrDefault(Color(0xFF2F6BFF))
    Box(
        modifier = Modifier.size(size).background(Brush.linearGradient(listOf(base.copy(alpha = 0.85f), base.copy(alpha = 0.5f))), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(short.take(3), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = if (short.length > 2) 13.sp else 19.sp)
    }
}

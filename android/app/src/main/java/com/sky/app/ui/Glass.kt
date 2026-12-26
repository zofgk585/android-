package com.sky.app.ui

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Visual style flags the whole UI reads. */
data class SkyStyle(val glass: Boolean, val dark: Boolean)

val LocalSkyStyle = staticCompositionLocalOf { SkyStyle(glass = true, dark = false) }

private val SkyBlue = Color(0xFF2F7BFF)
private val SkyViolet = Color(0xFF7B5CFF)

private val LightScheme: ColorScheme = lightColorScheme(
    primary = SkyBlue,
    secondary = SkyViolet,
    background = Color(0xFFF2F4F8),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9ECF2),
    onSurface = Color(0xFF111318),
    onSurfaceVariant = Color(0xFF5B6170),
    error = Color(0xFFE5484D),
)

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF5B9BFF),
    secondary = Color(0xFF9D86FF),
    background = Color(0xFF0B0D12),
    surface = Color(0xFF161922),
    surfaceVariant = Color(0xFF1F2330),
    onSurface = Color(0xFFF1F3F8),
    onSurfaceVariant = Color(0xFF9AA1B2),
    error = Color(0xFFFF6369),
)

@Composable
fun SkyTheme(dark: Boolean, glass: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme) {
        CompositionLocalProvider(LocalSkyStyle provides SkyStyle(glass, dark)) {
            content()
        }
    }
}

/**
 * Screen backdrop. Glass mode draws slowly drifting, heavily blurred colour
 * fields so the translucent panels above have something to refract; the plain
 * theme is a flat Material background.
 */
@Composable
fun SkyBackground(content: @Composable BoxScope.() -> Unit) {
    val style = LocalSkyStyle.current
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(bg)) {
        if (style.glass) {
            val t = rememberInfiniteTransition(label = "bg")
            val p by t.animateFloat(
                0f, 1f,
                infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Reverse),
                label = "p",
            )
            val blobs = if (style.dark) listOf(
                Color(0xFF2A4BFF), Color(0xFF7A3CFF), Color(0xFF00B4D8), Color(0xFFFF4D8D),
            ) else listOf(
                Color(0xFF8EC5FF), Color(0xFFC6A8FF), Color(0xFF9BF0E1), Color(0xFFFFC2D6),
            )
            val alpha = if (style.dark) 0.55f else 0.85f
            Canvas(
                Modifier.fillMaxSize().then(
                    if (Build.VERSION.SDK_INT >= 31) Modifier.blur(80.dp) else Modifier,
                ),
            ) {
                val w = size.width; val h = size.height
                val r = w * 0.55f
                fun blob(c: Color, x: Float, y: Float) = drawCircle(
                    Brush.radialGradient(listOf(c.copy(alpha = alpha), c.copy(alpha = 0f)), Offset(x, y), r),
                    r, Offset(x, y),
                )
                blob(blobs[0], w * (0.15f + 0.25f * p), h * (0.12f + 0.08f * p))
                blob(blobs[1], w * (0.95f - 0.3f * p), h * (0.30f + 0.10f * p))
                blob(blobs[2], w * (0.20f + 0.20f * (1 - p)), h * (0.70f - 0.10f * p))
                blob(blobs[3], w * (0.85f - 0.15f * (1 - p)), h * (0.92f - 0.12f * p))
            }
        }
        content()
    }
}

/** Glass surface modifier: translucent fill, specular rim, soft lift. */
@Composable
fun Modifier.glassSurface(shape: Shape = RoundedCornerShape(24.dp), elevation: Dp = 10.dp): Modifier {
    val style = LocalSkyStyle.current
    val cs = MaterialTheme.colorScheme
    return if (style.glass) {
        val fillTop = if (style.dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.62f)
        val fillBottom = if (style.dark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.34f)
        val rimTop = Color.White.copy(alpha = if (style.dark) 0.45f else 0.95f)
        val rimBottom = Color.White.copy(alpha = if (style.dark) 0.06f else 0.25f)
        this
            .shadow(elevation, shape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(fillTop, fillBottom)))
            .background(
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = if (style.dark) 0.10f else 0.35f), Color.Transparent),
                    start = Offset.Zero, end = Offset(400f, 400f),
                ),
            )
            .border(1.dp, Brush.verticalGradient(listOf(rimTop, rimBottom)), shape)
    } else {
        this
            .shadow(if (style.dark) 0.dp else 2.dp, shape)
            .clip(shape)
            .background(cs.surface)
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .glassSurface()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(padding),
        content = content,
    )
}

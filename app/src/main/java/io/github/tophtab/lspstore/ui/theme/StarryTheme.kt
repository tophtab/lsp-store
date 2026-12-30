package io.github.tophtab.lspstore.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.tophtab.lspstore.R
import kotlinx.coroutines.delay
import kotlin.random.Random

/*
 * 群星 look: the same starry wallpaper, blur, tint, nebula glow and accent the
 * 群星 panel uses (theme "星云紫"), with translucent "glass" surfaces on top.
 * It is a dark theme of its own; when it is on, the app is always dark.
 */

// 群星 panel tokens (constellation/ui/index.html, theme nebula)
private val Accent = Color(0xFFC9A7FF)
private val TextMain = Color(0xFFEEF1F8)
private val TextDim = Color(0xFFA4ADC2)
private val Base = Color(0xFF04040C)
private val Nebula1 = Color(0xFF7C4DFF) // 124,77,255
private val Nebula2 = Color(0xFF266EFF) // 38,110,255
private val Nebula3 = Color(0xFFFF5CAA) // 255,92,170

/** Glass surfaces: rgba(12,13,30,.46) for cards, near-opaque for sheets and dialogs. */
val StarryScheme =
    darkColorScheme(
        primary = Accent,
        onPrimary = Color(0xFF26124A),
        primaryContainer = Color(0xFF3B2C63),
        onPrimaryContainer = Color(0xFFEBDDFF),
        inversePrimary = Color(0xFF6B4FB0),
        secondary = Color(0xFF9DB8FF),
        onSecondary = Color(0xFF0F1E48),
        secondaryContainer = Color(0x4D266EFF),
        onSecondaryContainer = Color(0xFFDCE4FF),
        tertiary = Color(0xFFFFA6C9),
        onTertiary = Color(0xFF4A1030),
        tertiaryContainer = Color(0xFF5C2747),
        onTertiaryContainer = Color(0xFFFFD8E8),
        background = Color.Transparent,
        onBackground = TextMain,
        surface = Color(0x4D0C0D1E),
        onSurface = TextMain,
        surfaceVariant = Color(0x1FFFFFFF),
        onSurfaceVariant = TextDim,
        surfaceTint = Accent,
        inverseSurface = TextMain,
        inverseOnSurface = Color(0xFF121426),
        error = Color(0xFFFF8A8A),
        onError = Color(0xFF4A0A0A),
        errorContainer = Color(0xFF5C1F24),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0x60FFFFFF),
        outlineVariant = Color(0x17FFFFFF),
        scrim = Color(0xFF000000),
        surfaceBright = Color(0x33FFFFFF),
        surfaceDim = Color(0x660C0D1E),
        surfaceContainerLowest = Color(0x4D0A0B18),
        surfaceContainerLow = Color(0x8A0C0D1E),
        surfaceContainer = Color(0xA60C0D1E),
        surfaceContainerHigh = Color(0xEB12162A),
        surfaceContainerHighest = Color(0xF0181C36),
    )

/** The 群星 sky behind every screen: wallpaper, blur, tint, nebula and the odd meteor. */
@Composable
fun StarryBackdrop(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().background(Base)) {
        Image(
            painter = painterResource(R.drawable.starry_wall),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            // Keep the constellation (right of centre in the landscape wallpaper) in view on a phone.
            // Pre-blurred in the asset so Android 10-11 match and Android 12+ skip per-frame RenderEffect blur.
            alignment = BiasAlignment(0.42f, 0f),
            modifier = Modifier.fillMaxSize(),
        )
        // #tint: rgba(4,4,12,.62) → rgba(6,4,16,.72) plus cached nebula glows so
        // gradient shaders are allocated only when the viewport size changes.
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val tintBrush =
                        Brush.verticalGradient(
                            listOf(Color(0x8C04040C), Color(0xA6060410)),
                        )
                    val glows =
                        listOf(
                            Triple(Offset(size.width * 0.78f, size.height * 0.18f), size.maxDimension * 0.38f, Nebula1.copy(alpha = 0.42f * 0.6f)),
                            Triple(Offset(size.width * 0.18f, size.height * 0.82f), size.maxDimension * 0.34f, Nebula2.copy(alpha = 0.38f * 0.6f)),
                            Triple(Offset(size.width * 0.58f, size.height * 0.58f), size.maxDimension * 0.22f, Nebula3.copy(alpha = 0.22f * 0.6f)),
                        ).map { (center, radius, color) ->
                            val brush =
                                if (radius > 0f) {
                                    Brush.radialGradient(
                                        listOf(color, Color.Transparent),
                                        center = center,
                                        radius = radius,
                                    )
                                } else {
                                    null
                                }
                            Triple(center, radius, brush)
                        }
                    onDrawBehind {
                        drawRect(brush = tintBrush)
                        glows.forEach { (center, radius, brush) ->
                            if (brush != null) {
                                drawCircle(brush = brush, radius = radius, center = center)
                            }
                        }
                    }
                },
        )
        Meteors()
    }
}

@Composable
private fun Meteors() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val progress = remember { Animatable(1f) }
    var seed by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val scale =
                runCatching {
                    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                }.getOrDefault(1f)
            if (scale <= 0f) {
                progress.snapTo(1f)
                return@repeatOnLifecycle
            }
            while (true) {
                delay(6_000L + Random.nextLong(9_000L))
                seed = Random.nextFloat()
                progress.snapTo(0f)
                progress.animateTo(1f, tween(durationMillis = 1_400, easing = LinearEasing))
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val l = progress.value
        if (l >= 1f) return@Canvas
        val s = seed
        val startX = size.width * (0.35f + 0.6f * s)
        val startY = size.height * (0.05f + 0.3f * ((s * 7.3f) % 1f))
        val v = 9f
        val x = startX - l * v * 55f
        val y = startY + l * v * 28f
        drawLine(
            brush =
                Brush.linearGradient(
                    listOf(Color(0xFFFFF0D2).copy(alpha = 0.9f * (1 - l)), Color.Transparent),
                    start = Offset(x, y),
                    end = Offset(x + 90.dp.toPx(), y - 45.dp.toPx()),
                ),
            start = Offset(x, y),
            end = Offset(x + 90.dp.toPx(), y - 45.dp.toPx()),
            strokeWidth = 1.4.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

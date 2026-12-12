package io.github.tophtab.lspstore.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.domain.model.ThemePalette

/** Effective dark-theme flag for the app's own theme (not just system night mode). */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/** Whether the starry glass backdrop theme is active. */
val LocalIsStarryTheme = staticCompositionLocalOf { false }

/** 16dp panels, 12dp controls — clean modern geometry. */
val Shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun LspStoreTheme(
    palette: ThemePalette = ThemePalette.TEAL,
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    amoled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dynamicActive = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val starry = !dynamicActive && palette == ThemePalette.STARRY
    val effectiveDark = starry || darkTheme
    val baseScheme = when {
        starry -> StarryScheme
        dynamicActive -> {
            val context = LocalContext.current
            if (effectiveDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        else -> paletteColorScheme(palette = palette, dark = effectiveDark, amoled = amoled)
    }
    // AMOLED is an independent preference: it also applies on top of a dynamic
    // (Material You) dark scheme using neutral pure-black surfaces.
    val colorScheme = if (!starry && effectiveDark && amoled && dynamicActive) {
        baseScheme.copy(
            background = MonochromeAmoledScheme.background,
            surface = MonochromeAmoledScheme.surface,
            surfaceDim = MonochromeAmoledScheme.surfaceDim,
            surfaceContainerLowest = MonochromeAmoledScheme.surfaceContainerLowest,
            surfaceContainerLow = MonochromeAmoledScheme.surfaceContainerLow,
            surfaceContainer = MonochromeAmoledScheme.surfaceContainer,
            surfaceContainerHigh = MonochromeAmoledScheme.surfaceContainerHigh,
            surfaceContainerHighest = MonochromeAmoledScheme.surfaceContainerHighest,
            outlineVariant = MonochromeAmoledScheme.outlineVariant,
        )
    } else {
        baseScheme
    }

    CompositionLocalProvider(
        LocalKomiType provides ClassicType,
        LocalIsDarkTheme provides effectiveDark,
        LocalIsStarryTheme provides starry,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = Shapes,
            content = content,
        )
    }
}

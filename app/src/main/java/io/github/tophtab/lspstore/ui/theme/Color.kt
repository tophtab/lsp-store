package io.github.tophtab.lspstore.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import io.github.tophtab.lspstore.domain.model.ThemePalette

/**
 * Refined Brand Teal ("深海青" — default):
 * Crisp neutral cool-alabaster canvas (#F5F7F8), pure white elevated cards (#FFFFFF),
 * deep high-contrast oceanic teal primary (#0B7278), soft airy cyan container (#D6F2F0)
 * echoing the icon's background, and rose-coral tertiary (#C95074) echoing the icon's
 * accent triangle.
 */
val TealLightScheme =
    lightColorScheme(
        primary = Color(0xFF0B7278),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD6F2F0),
        onPrimaryContainer = Color(0xFF04393D),
        secondary = Color(0xFF476266),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFDCEAEB),
        onSecondaryContainer = Color(0xFF122D30),
        tertiary = Color(0xFFBF4369),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFFFE4EC),
        onTertiaryContainer = Color(0xFF6B1733),
        error = Color(0xFFCE291E),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF5F7F8),
        onBackground = Color(0xFF11181C),
        surface = Color(0xFFF5F7F8),
        onSurface = Color(0xFF11181C),
        surfaceVariant = Color(0xFFE7EDEF),
        onSurfaceVariant = Color(0xFF53636B),
        outline = Color(0xFF708088),
        outlineVariant = Color(0xFFE2E8EC),
        inverseSurface = Color(0xFF222A2E),
        inverseOnSurface = Color(0xFFF0F4F6),
        inversePrimary = Color(0xFF58D5D0),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFF0B7278),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE6ECEE),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFEEF2F4),
        surfaceContainerHigh = Color(0xFFE7EDEF),
        surfaceContainerHighest = Color(0xFFDEE6E9),
    )

val TealDarkScheme =
    darkColorScheme(
        primary = Color(0xFF58D5D0),
        onPrimary = Color(0xFF003336),
        primaryContainer = Color(0xFF10464A),
        onPrimaryContainer = Color(0xFFC8F5F3),
        secondary = Color(0xFFAECBD0),
        onSecondary = Color(0xFF193438),
        secondaryContainer = Color(0xFF273F43),
        onSecondaryContainer = Color(0xFFDCEAEB),
        tertiary = Color(0xFFFF9AB8),
        onTertiary = Color(0xFF541028),
        tertiaryContainer = Color(0xFF4D1E31),
        onTertiaryContainer = Color(0xFFFFD8E4),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF0E1215),
        onBackground = Color(0xFFEBF0F3),
        surface = Color(0xFF0E1215),
        onSurface = Color(0xFFEBF0F3),
        surfaceVariant = Color(0xFF222B31),
        onSurfaceVariant = Color(0xFF94A3AC),
        outline = Color(0xFF6F818B),
        outlineVariant = Color(0xFF232D33),
        inverseSurface = Color(0xFFEBF0F3),
        inverseOnSurface = Color(0xFF1B2226),
        inversePrimary = Color(0xFF0B7278),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFF58D5D0),
        surfaceBright = Color(0xFF2D373E),
        surfaceDim = Color(0xFF0A0D10),
        surfaceContainerLowest = Color(0xFF0A0E10),
        surfaceContainerLow = Color(0xFF161C20),
        surfaceContainer = Color(0xFF1B2227),
        surfaceContainerHigh = Color(0xFF222B31),
        surfaceContainerHighest = Color(0xFF2B353C),
    )

internal fun ColorScheme.toAmoled(
    surfaceContainerLow: Color = Color(0xFF111214),
    surfaceContainer: Color = Color(0xFF16171A),
    surfaceContainerHigh: Color = Color(0xFF1E2024),
    surfaceContainerHighest: Color = Color(0xFF27292F),
    outlineVariant: Color = Color(0xFF202227),
    surfaceVariant: Color = surfaceContainerHigh,
    surfaceBright: Color = lerp(Color.Black, this.surfaceBright, 0.82f),
): ColorScheme =
    copy(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceDim = Color(0xFF000000),
        surfaceBright = surfaceBright,
        surfaceVariant = surfaceVariant,
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        outlineVariant = outlineVariant,
    )

/**
 * Darkens a dynamic dark [ColorScheme] toward pure black for AMOLED displays
 * while preserving wallpaper hue/chroma and monotonic container elevation.
 */
internal fun ColorScheme.toDynamicAmoled(): ColorScheme {
    val low = lerp(Color.Black, surfaceContainerLow, 0.65f)
    val mid = lerp(Color.Black, surfaceContainer, 0.72f)
    val high = lerp(Color.Black, surfaceContainerHigh, 0.78f)
    val highest = lerp(Color.Black, surfaceContainerHighest, 0.84f)
    val bright = lerp(Color.Black, surfaceBright, 0.82f)
    val outlineVar = lerp(Color.Black, outlineVariant, 0.75f)
    return copy(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceDim = Color(0xFF000000),
        surfaceBright = bright,
        surfaceVariant = high,
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = low,
        surfaceContainer = mid,
        surfaceContainerHigh = high,
        surfaceContainerHighest = highest,
        outlineVariant = outlineVar,
    )
}

val TealAmoledScheme =
    TealDarkScheme.toAmoled(
        surfaceContainerLow = Color(0xFF111518),
        surfaceContainer = Color(0xFF161B1F),
        surfaceContainerHigh = Color(0xFF1C2227),
        surfaceContainerHighest = Color(0xFF252D33),
        outlineVariant = Color(0xFF1D252A),
    )

/**
 * Modern Cobalt ("现代钴蓝"):
 * Clean porcelain slate canvas, pure white cards, vivid cobalt blue primary and
 * indigo-violet tertiary accents.
 */
val CobaltLightScheme =
    lightColorScheme(
        primary = Color(0xFF1E59DB),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDCE8FF),
        onPrimaryContainer = Color(0xFF0F2D75),
        secondary = Color(0xFF525F7A),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE1E8F5),
        onSecondaryContainer = Color(0xFF1A253D),
        tertiary = Color(0xFF7C3AED),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFEDE9FE),
        onTertiaryContainer = Color(0xFF4C1D95),
        error = Color(0xFFDC2626),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
        background = Color(0xFFF5F7FB),
        onBackground = Color(0xFF111622),
        surface = Color(0xFFF5F7FB),
        onSurface = Color(0xFF111622),
        surfaceVariant = Color(0xFFE6EBF4),
        onSurfaceVariant = Color(0xFF5A6478),
        outline = Color(0xFF717B8F),
        outlineVariant = Color(0xFFE2E7F0),
        inverseSurface = Color(0xFF212735),
        inverseOnSurface = Color(0xFFF0F3FA),
        inversePrimary = Color(0xFF78A6FF),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFF1E59DB),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE4E9F2),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFEEF1F7),
        surfaceContainerHigh = Color(0xFFE6EBF4),
        surfaceContainerHighest = Color(0xFFDCE3EF),
    )

val CobaltDarkScheme =
    darkColorScheme(
        primary = Color(0xFF78A6FF),
        onPrimary = Color(0xFF062052),
        primaryContainer = Color(0xFF1B356B),
        onPrimaryContainer = Color(0xFFDCE8FF),
        secondary = Color(0xFFB4C1DA),
        onSecondary = Color(0xFF222E46),
        secondaryContainer = Color(0xFF2A354B),
        onSecondaryContainer = Color(0xFFE1E8F5),
        tertiary = Color(0xFFC4B5FD),
        onTertiary = Color(0xFF2E1065),
        tertiaryContainer = Color(0xFF3B276B),
        onTertiaryContainer = Color(0xFFEDE9FE),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF0E1117),
        onBackground = Color(0xFFEAEFF7),
        surface = Color(0xFF0E1117),
        onSurface = Color(0xFFEAEFF7),
        surfaceVariant = Color(0xFF222A38),
        onSurfaceVariant = Color(0xFF94A0B8),
        outline = Color(0xFF707D96),
        outlineVariant = Color(0xFF242C3B),
        inverseSurface = Color(0xFFEAEFF7),
        inverseOnSurface = Color(0xFF1B202B),
        inversePrimary = Color(0xFF1E59DB),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFF78A6FF),
        surfaceBright = Color(0xFF2C3546),
        surfaceDim = Color(0xFF0A0D12),
        surfaceContainerLowest = Color(0xFF0A0C11),
        surfaceContainerLow = Color(0xFF161B24),
        surfaceContainer = Color(0xFF1C222D),
        surfaceContainerHigh = Color(0xFF222A38),
        surfaceContainerHighest = Color(0xFF2A3445),
    )

val CobaltAmoledScheme =
    CobaltDarkScheme.toAmoled(
        surfaceContainerLow = Color(0xFF10141C),
        surfaceContainer = Color(0xFF151A24),
        surfaceContainerHigh = Color(0xFF1B2230),
        surfaceContainerHighest = Color(0xFF232C3D),
        outlineVariant = Color(0xFF1D2432),
    )

/**
 * Monochrome Editorial ("极简黑白"):
 * Neutral paper/obsidian grays paired with high-contrast ink actions and restrained
 * emerald-teal semantic accents, matching the Geist type system.
 */
val MonochromeLightScheme =
    lightColorScheme(
        primary = Color(0xFF17181C),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFE8E9ED),
        onPrimaryContainer = Color(0xFF17181C),
        secondary = Color(0xFF565963),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFECEEF1),
        onSecondaryContainer = Color(0xFF1D1F24),
        tertiary = Color(0xFF0B7C72),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFCCFBF1),
        onTertiaryContainer = Color(0xFF115E59),
        error = Color(0xFFCE2222),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
        background = Color(0xFFF6F6F7),
        onBackground = Color(0xFF141518),
        surface = Color(0xFFF6F6F7),
        onSurface = Color(0xFF141518),
        surfaceVariant = Color(0xFFE8E9EC),
        onSurfaceVariant = Color(0xFF575A63),
        outline = Color(0xFF737680),
        outlineVariant = Color(0xFFE4E5E9),
        inverseSurface = Color(0xFF202126),
        inverseOnSurface = Color(0xFFF3F4F6),
        inversePrimary = Color(0xFFE5E7EB),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFF17181C),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE5E6EA),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFEFEFF1),
        surfaceContainerHigh = Color(0xFFE8E9EC),
        surfaceContainerHighest = Color(0xFFDFE0E5),
    )

val MonochromeDarkScheme =
    darkColorScheme(
        primary = Color(0xFFF3F4F6),
        onPrimary = Color(0xFF111215),
        primaryContainer = Color(0xFF292B31),
        onPrimaryContainer = Color(0xFFF3F4F6),
        secondary = Color(0xFFB4B7C0),
        onSecondary = Color(0xFF222429),
        secondaryContainer = Color(0xFF2B2D33),
        onSecondaryContainer = Color(0xFFE6E7EB),
        tertiary = Color(0xFF2DD4BF),
        onTertiary = Color(0xFF042F2E),
        tertiaryContainer = Color(0xFF123C38),
        onTertiaryContainer = Color(0xFF99F6E4),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF0C0C0E),
        onBackground = Color(0xFFF2F3F5),
        surface = Color(0xFF0C0C0E),
        onSurface = Color(0xFFF2F3F5),
        surfaceVariant = Color(0xFF24262B),
        onSurfaceVariant = Color(0xFF9A9DA6),
        outline = Color(0xFF747781),
        outlineVariant = Color(0xFF26282E),
        inverseSurface = Color(0xFFF2F3F5),
        inverseOnSurface = Color(0xFF1A1B1F),
        inversePrimary = Color(0xFF17181C),
        scrim = Color(0xFF000000),
        surfaceTint = Color(0xFFF3F4F6),
        surfaceBright = Color(0xFF303238),
        surfaceDim = Color(0xFF08080A),
        surfaceContainerLowest = Color(0xFF08080A),
        surfaceContainerLow = Color(0xFF151619),
        surfaceContainer = Color(0xFF1B1C20),
        surfaceContainerHigh = Color(0xFF24262B),
        surfaceContainerHighest = Color(0xFF2E3037),
    )

val MonochromeAmoledScheme = MonochromeDarkScheme.toAmoled()

fun paletteColorScheme(
    palette: ThemePalette,
    dark: Boolean,
    amoled: Boolean = false,
): ColorScheme =
    when (palette) {
        ThemePalette.TEAL -> {
            when {
                !dark -> TealLightScheme
                amoled -> TealAmoledScheme
                else -> TealDarkScheme
            }
        }

        ThemePalette.COBALT -> {
            when {
                !dark -> CobaltLightScheme
                amoled -> CobaltAmoledScheme
                else -> CobaltDarkScheme
            }
        }

        ThemePalette.MONOCHROME -> {
            when {
                !dark -> MonochromeLightScheme
                amoled -> MonochromeAmoledScheme
                else -> MonochromeDarkScheme
            }
        }

        ThemePalette.STARRY -> {
            StarryScheme
        }
    }

fun paletteSwatchColors(
    palette: ThemePalette,
    dark: Boolean,
): List<Color> =
    when (palette) {
        ThemePalette.TEAL -> {
            val c = paletteColorScheme(palette, dark = dark).primary
            listOf(c, c)
        }

        ThemePalette.COBALT -> {
            val c = paletteColorScheme(palette, dark = dark).primary
            listOf(c, c)
        }

        ThemePalette.MONOCHROME -> {
            val c = paletteColorScheme(palette, dark = dark).primary
            listOf(c, c)
        }

        ThemePalette.STARRY -> {
            listOf(
                Color(0xFF6B3DF0),
                Color(0xFF1F63EB),
                Color(0xFFC2186A),
            )
        }
    }

fun paletteSwatchCheckColor(
    palette: ThemePalette,
    dark: Boolean,
): Color =
    when (palette) {
        ThemePalette.STARRY -> Color.White
        else -> paletteColorScheme(palette, dark = dark).onPrimary
    }

fun paletteSwatchBrush(
    palette: ThemePalette,
    dark: Boolean,
): Brush = Brush.linearGradient(paletteSwatchColors(palette, dark))

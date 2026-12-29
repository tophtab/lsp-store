package io.github.tophtab.lspstore.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.github.tophtab.lspstore.domain.model.ThemePalette

/**
 * Brand Teal ("深海青" — default), following the fish-tag icon palette:
 * Warm paper canvas (#F5F8F3), crisp white cards (#FFFFFF), deep emerald primary (#006950),
 * mint primary container (#B1F4D9), and terracotta fold accent (#A43E16 / #FF9965 in dark).
 */
val TealLightScheme = lightColorScheme(
    primary = Color(0xFF006950),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB1F4D9),
    onPrimaryContainer = Color(0xFF003D2F),
    secondary = Color(0xFFA43E16),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCA),
    onSecondaryContainer = Color(0xFF662303),
    tertiary = Color(0xFFA43E16),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDBCA),
    onTertiaryContainer = Color(0xFF662303),
    error = Color(0xFFAB2631),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF410006),
    background = Color(0xFFF5F8F3),
    onBackground = Color(0xFF132623),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF132623),
    surfaceVariant = Color(0xFFE4ECE5),
    onSurfaceVariant = Color(0xFF465C56),
    outline = Color(0xFF687B75),
    outlineVariant = Color(0xFFD8E3DC),
    inverseSurface = Color(0xFF1E322E),
    inverseOnSurface = Color(0xFFEAF3EE),
    inversePrimary = Color(0xFF6CE4BB),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF006950),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE2EBE3),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFECF2EA),
    surfaceContainerHigh = Color(0xFFE4ECE5),
    surfaceContainerHighest = Color(0xFFDCE6DE),
)

val TealDarkScheme = darkColorScheme(
    primary = Color(0xFF6CE4BB),
    onPrimary = Color(0xFF00392B),
    primaryContainer = Color(0xFF00523F),
    onPrimaryContainer = Color(0xFFB1F4D9),
    secondary = Color(0xFFFF9965),
    onSecondary = Color(0xFF552005),
    secondaryContainer = Color(0xFF742C08),
    onSecondaryContainer = Color(0xFFFFDBCA),
    tertiary = Color(0xFFFF9965),
    onTertiary = Color(0xFF552005),
    tertiaryContainer = Color(0xFF742C08),
    onTertiaryContainer = Color(0xFFFFDBCA),
    error = Color(0xFFFFB4B9),
    onError = Color(0xFF5C0015),
    errorContainer = Color(0xFF831123),
    onErrorContainer = Color(0xFFFFDADF),
    background = Color(0xFF0D1817),
    onBackground = Color(0xFFE3EFEA),
    surface = Color(0xFF162624),
    onSurface = Color(0xFFE3EFEA),
    surfaceVariant = Color(0xFF213432),
    onSurfaceVariant = Color(0xFFAFC4BE),
    outline = Color(0xFF8CA69F),
    outlineVariant = Color(0xFF243835),
    inverseSurface = Color(0xFFE3EFEA),
    inverseOnSurface = Color(0xFF162624),
    inversePrimary = Color(0xFF006950),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF6CE4BB),
    surfaceBright = Color(0xFF2B413E),
    surfaceDim = Color(0xFF091211),
    surfaceContainerLowest = Color(0xFF091211),
    surfaceContainerLow = Color(0xFF162624),
    surfaceContainer = Color(0xFF1B2E2B),
    surfaceContainerHigh = Color(0xFF213432),
    surfaceContainerHighest = Color(0xFF283E3B),
)

internal fun ColorScheme.toAmoled(
    surfaceContainerLow: Color = Color(0xFF111214),
    surfaceContainer: Color = Color(0xFF16171A),
    surfaceContainerHigh: Color = Color(0xFF1E2024),
    surfaceContainerHighest: Color = Color(0xFF27292F),
    outlineVariant: Color = Color(0xFF202227),
): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceDim = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = surfaceContainerLow,
    surfaceContainer = surfaceContainer,
    surfaceContainerHigh = surfaceContainerHigh,
    surfaceContainerHighest = surfaceContainerHighest,
    outlineVariant = outlineVariant,
)

val TealAmoledScheme = TealDarkScheme.toAmoled(
    surfaceContainerLow = Color(0xFF101918),
    surfaceContainer = Color(0xFF152220),
    surfaceContainerHigh = Color(0xFF1B2B29),
    surfaceContainerHighest = Color(0xFF223633),
    outlineVariant = Color(0xFF1D2E2B),
)

/**
 * Modern Cobalt ("现代钴蓝"):
 * Clean porcelain slate canvas, pure white cards, vivid cobalt blue primary and
 * indigo-violet tertiary accents.
 */
val CobaltLightScheme = lightColorScheme(
    primary = Color(0xFF2563EB),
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
    outline = Color(0xFF8C96AA),
    outlineVariant = Color(0xFFE2E7F0),
    inverseSurface = Color(0xFF212735),
    inverseOnSurface = Color(0xFFF0F3FA),
    inversePrimary = Color(0xFF78A6FF),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF2563EB),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE4E9F2),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEEF1F7),
    surfaceContainerHigh = Color(0xFFE6EBF4),
    surfaceContainerHighest = Color(0xFFDCE3EF),
)

val CobaltDarkScheme = darkColorScheme(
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
    outline = Color(0xFF606C84),
    outlineVariant = Color(0xFF242C3B),
    inverseSurface = Color(0xFFEAEFF7),
    inverseOnSurface = Color(0xFF1B202B),
    inversePrimary = Color(0xFF2563EB),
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

val CobaltAmoledScheme = CobaltDarkScheme.toAmoled(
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
val MonochromeLightScheme = lightColorScheme(
    primary = Color(0xFF17181C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8E9ED),
    onPrimaryContainer = Color(0xFF17181C),
    secondary = Color(0xFF565963),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECEEF1),
    onSecondaryContainer = Color(0xFF1D1F24),
    tertiary = Color(0xFF0D9488),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF115E59),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFF6F6F7),
    onBackground = Color(0xFF141518),
    surface = Color(0xFFF6F6F7),
    onSurface = Color(0xFF141518),
    surfaceVariant = Color(0xFFE8E9EC),
    onSurfaceVariant = Color(0xFF666972),
    outline = Color(0xFF91949E),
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

val MonochromeDarkScheme = darkColorScheme(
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
    outline = Color(0xFF666972),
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
): ColorScheme = when (palette) {
    ThemePalette.TEAL -> when {
        !dark -> TealLightScheme
        amoled -> TealAmoledScheme
        else -> TealDarkScheme
    }

    ThemePalette.COBALT -> when {
        !dark -> CobaltLightScheme
        amoled -> CobaltAmoledScheme
        else -> CobaltDarkScheme
    }

    ThemePalette.MONOCHROME -> when {
        !dark -> MonochromeLightScheme
        amoled -> MonochromeAmoledScheme
        else -> MonochromeDarkScheme
    }

    ThemePalette.STARRY -> StarryScheme
}

fun paletteSwatchBrush(palette: ThemePalette, dark: Boolean): Brush = when (palette) {
    ThemePalette.TEAL -> {
        val c = if (dark) Color(0xFF6CE4BB) else Color(0xFF006950)
        Brush.linearGradient(listOf(c, c))
    }

    ThemePalette.COBALT -> {
        val c = if (dark) Color(0xFF78A6FF) else Color(0xFF2563EB)
        Brush.linearGradient(listOf(c, c))
    }

    ThemePalette.MONOCHROME -> {
        val c = if (dark) Color(0xFFE5E7EB) else Color(0xFF17181C)
        Brush.linearGradient(listOf(c, c))
    }

    ThemePalette.STARRY -> Brush.linearGradient(
        listOf(Color(0xFF7C4DFF), Color(0xFF266EFF), Color(0xFFFF5CAA)),
    )
}

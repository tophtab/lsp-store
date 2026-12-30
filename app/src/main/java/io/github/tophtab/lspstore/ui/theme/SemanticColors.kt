package io.github.tophtab.lspstore.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Paired semantic status tokens ensuring WCAG 2.1 AA contrast (>= 4.5:1)
 * between [onContainer] text and [container] backgrounds across every theme.
 */
@Immutable
data class SemanticRole(
    val container: Color,
    val onContainer: Color,
    val accent: Color,
    val border: Color,
)

@Immutable
data class SemanticColors(
    val positive: SemanticRole,
    val warning: SemanticRole,
    val important: SemanticRole,
    val info: SemanticRole,
    val danger: SemanticRole,
)

fun semanticColorsFor(
    colorScheme: ColorScheme,
    dark: Boolean,
    amoled: Boolean = false,
    starry: Boolean = false,
): SemanticColors {
    val borderAlpha = if (dark) 0.35f else 0.25f
    val info =
        SemanticRole(
            container = colorScheme.primaryContainer,
            onContainer = colorScheme.onPrimaryContainer,
            accent = colorScheme.primary,
            border = colorScheme.primary.copy(alpha = borderAlpha),
        )
    val danger =
        SemanticRole(
            container = colorScheme.errorContainer,
            onContainer = colorScheme.onErrorContainer,
            accent = colorScheme.error,
            border = colorScheme.error.copy(alpha = borderAlpha),
        )
    if (!dark) {
        return SemanticColors(
            positive =
                SemanticRole(
                    container = Color(0xFFDCFCE7),
                    onContainer = Color(0xFF14532D),
                    accent = Color(0xFF15803D),
                    border = Color(0xFF15803D).copy(alpha = borderAlpha),
                ),
            warning =
                SemanticRole(
                    container = Color(0xFFFEF3C7),
                    onContainer = Color(0xFF78350F),
                    accent = Color(0xFFB45309),
                    border = Color(0xFFB45309).copy(alpha = borderAlpha),
                ),
            important =
                SemanticRole(
                    container = Color(0xFFF3E8FF),
                    onContainer = Color(0xFF4C1D95),
                    accent = Color(0xFF7C3AED),
                    border = Color(0xFF7C3AED).copy(alpha = borderAlpha),
                ),
            info = info,
            danger = danger,
        )
    }

    val positiveContainer =
        when {
            amoled -> Color(0xFF0E2918)
            starry -> Color(0xFF122F20)
            else -> Color(0xFF12301E)
        }
    val warningContainer =
        when {
            amoled -> Color(0xFF2B1E08)
            starry -> Color(0xFF33230C)
            else -> Color(0xFF33230A)
        }
    val importantContainer =
        when {
            amoled -> Color(0xFF21163A)
            starry -> Color(0xFF2D1D52)
            else -> Color(0xFF2A1C4A)
        }
    return SemanticColors(
        positive =
            SemanticRole(
                container = positiveContainer,
                onContainer = Color(0xFFBBF7D0),
                accent = Color(0xFF4ADE80),
                border = Color(0xFF4ADE80).copy(alpha = borderAlpha),
            ),
        warning =
            SemanticRole(
                container = warningContainer,
                onContainer = Color(0xFFFDE68A),
                accent = Color(0xFFF5B942),
                border = Color(0xFFF5B942).copy(alpha = borderAlpha),
            ),
        important =
            SemanticRole(
                container = importantContainer,
                onContainer = Color(0xFFE9D5FF),
                accent = Color(0xFFC4B5FD),
                border = Color(0xFFC4B5FD).copy(alpha = borderAlpha),
            ),
        info = info,
        danger = danger,
    )
}

val LocalSemanticColors =
    staticCompositionLocalOf {
        semanticColorsFor(TealLightScheme, dark = false)
    }

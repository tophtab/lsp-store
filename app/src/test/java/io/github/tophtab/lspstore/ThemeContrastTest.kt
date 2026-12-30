package io.github.tophtab.lspstore

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.ui.theme.StarryScheme
import io.github.tophtab.lspstore.ui.theme.paletteColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ThemeContrastTest {
    private val opaqueSchemes: List<Pair<String, ColorScheme>> =
        buildList {
            listOf(ThemePalette.TEAL, ThemePalette.COBALT, ThemePalette.MONOCHROME).forEach { palette ->
                add("${palette.name}Light" to paletteColorScheme(palette, dark = false, amoled = false))
                add("${palette.name}Dark" to paletteColorScheme(palette, dark = true, amoled = false))
                add("${palette.name}Amoled" to paletteColorScheme(palette, dark = true, amoled = true))
            }
        }

    @Test
    fun `all 9 opaque schemes meet WCAG 2_1 AA text and UI contrast`() {
        val failures = mutableListOf<String>()
        opaqueSchemes.forEach { (name, scheme) ->
            auditScheme(name, scheme, base = null, failures = failures)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `starry scheme meets WCAG 2_1 AA contrast over base sky and nebula peak`() {
        val failures = mutableListOf<String>()
        listOf(
            "Starry(sky)" to Color(0xFF04040C),
            "Starry(nebula)" to Color(0xFF251C4A),
        ).forEach { (label, base) ->
            auditScheme(label, StarryScheme, base = base, failures = failures)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `amoled schemes preserve pure black backgrounds`() {
        listOf(ThemePalette.TEAL, ThemePalette.COBALT, ThemePalette.MONOCHROME).forEach { palette ->
            val amoled = paletteColorScheme(palette, dark = true, amoled = true)
            assertEquals("$palette amoled background", Color.Black, amoled.background)
            assertEquals("$palette amoled surface", Color.Black, amoled.surface)
        }
    }

    private fun auditScheme(
        name: String,
        s: ColorScheme,
        base: Color?,
        failures: MutableList<String>,
    ) {
        val textPairs =
            listOf(
                "onPrimary/primary" to (s.onPrimary to s.primary),
                "onPrimaryContainer/primaryContainer" to (s.onPrimaryContainer to s.primaryContainer),
                "onSecondary/secondary" to (s.onSecondary to s.secondary),
                "onSecondaryContainer/secondaryContainer" to (s.onSecondaryContainer to s.secondaryContainer),
                "onTertiary/tertiary" to (s.onTertiary to s.tertiary),
                "onTertiaryContainer/tertiaryContainer" to (s.onTertiaryContainer to s.tertiaryContainer),
                "onError/error" to (s.onError to s.error),
                "onErrorContainer/errorContainer" to (s.onErrorContainer to s.errorContainer),
                "onBackground/background" to (s.onBackground to s.background),
                "onSurface/surface" to (s.onSurface to s.surface),
                "onSurface/surfaceContainerLow" to (s.onSurface to s.surfaceContainerLow),
                "onSurface/surfaceContainer" to (s.onSurface to s.surfaceContainer),
                "onSurface/surfaceContainerHigh" to (s.onSurface to s.surfaceContainerHigh),
                "onSurface/surfaceContainerHighest" to (s.onSurface to s.surfaceContainerHighest),
                "onSurfaceVariant/surface" to (s.onSurfaceVariant to s.surface),
                "onSurfaceVariant/surfaceContainerLow" to (s.onSurfaceVariant to s.surfaceContainerLow),
                "onSurfaceVariant/surfaceContainer" to (s.onSurfaceVariant to s.surfaceContainer),
                "onSurfaceVariant/surfaceContainerHigh" to (s.onSurfaceVariant to s.surfaceContainerHigh),
                "onSurfaceVariant/surfaceContainerHighest" to (s.onSurfaceVariant to s.surfaceContainerHighest),
                "primary/surface" to (s.primary to s.surface),
                "primary/surfaceContainerLow" to (s.primary to s.surfaceContainerLow),
                "primary/surfaceContainer" to (s.primary to s.surfaceContainer),
                "primary/surfaceContainerHigh" to (s.primary to s.surfaceContainerHigh),
                "error/surface" to (s.error to s.surface),
                "error/surfaceContainerLow" to (s.error to s.surfaceContainerLow),
                "inverseOnSurface/inverseSurface" to (s.inverseOnSurface to s.inverseSurface),
                "inversePrimary/inverseSurface" to (s.inversePrimary to s.inverseSurface),
            )
        textPairs.forEach { (pair, colors) ->
            val ratio = contrastRatio(colors.first, colors.second, base)
            if (ratio < 4.5) {
                failures += "$name TEXT $pair = ${"%.2f".format(ratio)} (< 4.50)"
            }
        }

        val uiPairs =
            listOf(
                "outline/surface" to (s.outline to s.surface),
                "outline/surfaceContainerLow" to (s.outline to s.surfaceContainerLow),
                "outline/surfaceContainer" to (s.outline to s.surfaceContainer),
                "outline/surfaceContainerHigh" to (s.outline to s.surfaceContainerHigh),
            )
        uiPairs.forEach { (pair, colors) ->
            val ratio = contrastRatio(colors.first, colors.second, base)
            if (ratio < 3.0) {
                failures += "$name UI $pair = ${"%.2f".format(ratio)} (< 3.00)"
            }
        }
    }

    private fun contrastRatio(
        fg: Color,
        bg: Color,
        base: Color?,
    ): Double {
        val resolvedBg = if (base != null) compositeOver(bg, base) else bg
        val resolvedFg = compositeOver(fg, resolvedBg)
        val l1 = relativeLuminance(resolvedFg)
        val l2 = relativeLuminance(resolvedBg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun compositeOver(
        fg: Color,
        bg: Color,
    ): Color {
        val outA = fg.alpha + bg.alpha * (1f - fg.alpha)
        if (outA <= 0f) return Color.Transparent
        return Color(
            red = (fg.red * fg.alpha + bg.red * bg.alpha * (1f - fg.alpha)) / outA,
            green = (fg.green * fg.alpha + bg.green * bg.alpha * (1f - fg.alpha)) / outA,
            blue = (fg.blue * fg.alpha + bg.blue * bg.alpha * (1f - fg.alpha)) / outA,
            alpha = outA,
        )
    }

    private fun relativeLuminance(c: Color): Double {
        fun linear(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }
}

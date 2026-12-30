package io.github.tophtab.lspstore

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.ui.theme.StarryScheme
import io.github.tophtab.lspstore.ui.theme.paletteColorScheme
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {

    private data class NamedScheme(
        val name: String,
        val scheme: ColorScheme,
        val backdrops: List<Pair<String, Color>> = listOf("opaque" to Color.Black),
    )

    private val builtInSchemes = listOf(
        NamedScheme("TealLight", paletteColorScheme(ThemePalette.TEAL, dark = false, amoled = false)),
        NamedScheme("TealDark", paletteColorScheme(ThemePalette.TEAL, dark = true, amoled = false)),
        NamedScheme("TealAmoled", paletteColorScheme(ThemePalette.TEAL, dark = true, amoled = true)),
        NamedScheme("CobaltLight", paletteColorScheme(ThemePalette.COBALT, dark = false, amoled = false)),
        NamedScheme("CobaltDark", paletteColorScheme(ThemePalette.COBALT, dark = true, amoled = false)),
        NamedScheme("CobaltAmoled", paletteColorScheme(ThemePalette.COBALT, dark = true, amoled = true)),
        NamedScheme("MonochromeLight", paletteColorScheme(ThemePalette.MONOCHROME, dark = false, amoled = false)),
        NamedScheme("MonochromeDark", paletteColorScheme(ThemePalette.MONOCHROME, dark = true, amoled = false)),
        NamedScheme("MonochromeAmoled", paletteColorScheme(ThemePalette.MONOCHROME, dark = true, amoled = true)),
        NamedScheme(
            name = "Starry",
            scheme = StarryScheme,
            backdrops = listOf(
                "sky" to Color(0xFF04040C),
                "nebula" to Color(0xFF251C4A),
            ),
        ),
    )

    @Test
    fun `all 10 built-in schemes meet WCAG 2_1 AA text contrast`() {
        val failures = mutableListOf<String>()
        builtInSchemes.forEach { entry ->
            val s = entry.scheme
            val textPairs = listOf(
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
                "error/surfaceContainer" to (s.error to s.surfaceContainer),
                "error/surfaceContainerHigh" to (s.error to s.surfaceContainerHigh),
                "inverseOnSurface/inverseSurface" to (s.inverseOnSurface to s.inverseSurface),
                "inversePrimary/inverseSurface" to (s.inversePrimary to s.inverseSurface),
            )
            entry.backdrops.forEach { (backdropName, backdrop) ->
                textPairs.forEach { (pairName, colors) ->
                    val ratio = compositedContrast(colors.first, colors.second, backdrop)
                    if (ratio < WCAG_AA_TEXT) {
                        failures += "${entry.name}[$backdropName] $pairName = ${"%.2f".format(ratio)}:1 (< $WCAG_AA_TEXT:1)"
                    }
                }
            }
        }
        assertTrue(
            "WCAG 2.1 AA text contrast failures:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun `all 10 built-in schemes meet WCAG 2_1 AA UI outline contrast`() {
        val failures = mutableListOf<String>()
        builtInSchemes.forEach { entry ->
            val s = entry.scheme
            val uiPairs = listOf(
                "outline/surface" to (s.outline to s.surface),
                "outline/surfaceContainerLowest" to (s.outline to s.surfaceContainerLowest),
                "outline/surfaceContainerLow" to (s.outline to s.surfaceContainerLow),
                "outline/surfaceContainer" to (s.outline to s.surfaceContainer),
                "outline/surfaceContainerHigh" to (s.outline to s.surfaceContainerHigh),
                "outline/surfaceContainerHighest" to (s.outline to s.surfaceContainerHighest),
            )
            entry.backdrops.forEach { (backdropName, backdrop) ->
                uiPairs.forEach { (pairName, colors) ->
                    val ratio = compositedContrast(colors.first, colors.second, backdrop)
                    if (ratio < WCAG_AA_UI) {
                        failures += "${entry.name}[$backdropName] $pairName = ${"%.2f".format(ratio)}:1 (< $WCAG_AA_UI:1)"
                    }
                }
            }
        }
        assertTrue(
            "WCAG 2.1 AA UI contrast failures:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun `amoled palettes stay pure black and starry surfaces remain translucent`() {
        listOf(ThemePalette.TEAL, ThemePalette.COBALT, ThemePalette.MONOCHROME).forEach { palette ->
            val amoled = paletteColorScheme(palette, dark = true, amoled = true)
            assertEquals("$palette amoled background", Color.Black, amoled.background)
            assertEquals("$palette amoled surface", Color.Black, amoled.surface)
        }
        assertTrue("Starry surface should stay translucent", StarryScheme.surface.alpha < 1f)
        assertTrue("Starry surfaceContainerLow should stay translucent", StarryScheme.surfaceContainerLow.alpha < 1f)
        assertTrue("Starry outline should stay translucent", StarryScheme.outline.alpha < 1f)
    }

    private fun compositedContrast(fg: Color, bg: Color, backdrop: Color): Double {
        val resolvedBg = compositeOver(bg, backdrop)
        val resolvedFg = compositeOver(fg, resolvedBg)
        val l1 = relativeLuminance(resolvedFg)
        val l2 = relativeLuminance(resolvedBg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun compositeOver(fg: Color, bg: Color): Color {
        if (fg.alpha >= 1f) return fg
        val outAlpha = fg.alpha + bg.alpha * (1f - fg.alpha)
        if (outAlpha <= 0f) return Color.Transparent
        val r = (fg.red * fg.alpha + bg.red * bg.alpha * (1f - fg.alpha)) / outAlpha
        val g = (fg.green * fg.alpha + bg.green * bg.alpha * (1f - fg.alpha)) / outAlpha
        val b = (fg.blue * fg.alpha + bg.blue * bg.alpha * (1f - fg.alpha)) / outAlpha
        return Color(red = r, green = g, blue = b, alpha = outAlpha)
    }

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    companion object {
        private const val WCAG_AA_TEXT = 4.5
        private const val WCAG_AA_UI = 3.0
    }
}

package io.github.tophtab.lspstore

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.ui.screens.settings.appearanceCapabilities
import io.github.tophtab.lspstore.ui.theme.CobaltAmoledScheme
import io.github.tophtab.lspstore.ui.theme.MonochromeAmoledScheme
import io.github.tophtab.lspstore.ui.theme.StarryScheme
import io.github.tophtab.lspstore.ui.theme.TealAmoledScheme
import io.github.tophtab.lspstore.ui.theme.paletteColorScheme
import io.github.tophtab.lspstore.ui.theme.paletteSwatchCheckColor
import io.github.tophtab.lspstore.ui.theme.paletteSwatchColors
import io.github.tophtab.lspstore.ui.theme.semanticColorsFor
import io.github.tophtab.lspstore.ui.theme.toDynamicAmoled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ThemeAndAppearanceTest {
    @Test
    fun `standard palettes keep primary distinct from primaryContainer in light and dark`() {
        listOf(ThemePalette.TEAL, ThemePalette.COBALT, ThemePalette.MONOCHROME).forEach { palette ->
            val light = paletteColorScheme(palette, dark = false, amoled = false)
            val dark = paletteColorScheme(palette, dark = true, amoled = false)
            val amoled = paletteColorScheme(palette, dark = true, amoled = true)

            assertNotEquals("$palette light primary should differ from primaryContainer", light.primary, light.primaryContainer)
            assertNotEquals("$palette dark primary should differ from primaryContainer", dark.primary, dark.primaryContainer)
            assertNotEquals("$palette light card should lift from background", light.background, light.surfaceContainerLow)
            assertEquals("$palette amoled background must be pure black", 0xFF000000L, amoled.background.value.toLong() ushr 32)
        }
        assertEquals(StarryScheme, paletteColorScheme(ThemePalette.STARRY, dark = false, amoled = false))
    }

    @Test
    fun `starry palette disables theme mode and amoled while dynamic color can still override it`() {
        val starryCaps =
            appearanceCapabilities(
                palette = ThemePalette.STARRY,
                themeMode = ThemeMode.DARK,
                dynamicColor = false,
                sdkInt = 34,
            )
        assertTrue(starryCaps.starryActive)
        assertFalse(starryCaps.themeModeEnabled)
        assertFalse(starryCaps.amoledEnabled)
        assertTrue(starryCaps.dynamicColorVisible)

        val dynamicOverride =
            appearanceCapabilities(
                palette = ThemePalette.STARRY,
                themeMode = ThemeMode.DARK,
                dynamicColor = true,
                sdkInt = 34,
            )
        assertFalse(dynamicOverride.starryActive)
        assertTrue(dynamicOverride.themeModeEnabled)
        assertTrue(dynamicOverride.amoledEnabled)
    }

    @Test
    fun `light mode disables amoled while keeping theme mode enabled`() {
        val caps =
            appearanceCapabilities(
                palette = ThemePalette.TEAL,
                themeMode = ThemeMode.LIGHT,
                dynamicColor = false,
                sdkInt = 34,
            )

        assertFalse(caps.starryActive)
        assertTrue(caps.themeModeEnabled)
        assertFalse(caps.amoledEnabled)
        assertTrue(caps.dynamicColorVisible)
    }

    @Test
    fun `dynamic color is hidden below Android 12`() {
        val caps =
            appearanceCapabilities(
                palette = ThemePalette.STARRY,
                themeMode = ThemeMode.SYSTEM,
                dynamicColor = true,
                sdkInt = 30,
            )

        assertFalse(caps.dynamicColorVisible)
        assertTrue(caps.starryActive)
        assertFalse(caps.amoledEnabled)
    }

    @Test
    fun `backup preserves palette including starry and defaults safely for older payloads`() {
        val original =
            WebDavBackup(
                schemaVersion = WebDavBackup.SCHEMA_VERSION,
                exportedAt = 1L,
                library = LibraryBackup(schemaVersion = LibraryBackup.SCHEMA_VERSION),
                settings =
                    SettingsBackup(
                        themeMode = ThemeMode.DARK,
                        themePalette = ThemePalette.STARRY,
                    ),
            )
        val restored = WebDavBackup.decode(WebDavBackup.encode(original))
        assertEquals(ThemePalette.STARRY, restored.settings.themePalette)

        val legacyJson =
            WebDavBackup
                .encode(original)
                .replace("\"themePalette\": \"STARRY\",", "")
        val fromLegacy = WebDavBackup.decode(legacyJson)
        assertEquals(ThemePalette.TEAL, fromLegacy.settings.themePalette)
    }

    @Test
    fun `semantic roles meet WCAG AA contrast across all 10 built-in theme variants`() {
        val variants =
            buildList {
                listOf(ThemePalette.TEAL, ThemePalette.COBALT, ThemePalette.MONOCHROME).forEach { palette ->
                    add("$palette-light" to Triple(paletteColorScheme(palette, dark = false, amoled = false), false, false))
                    add("$palette-dark" to Triple(paletteColorScheme(palette, dark = true, amoled = false), true, false))
                    add("$palette-amoled" to Triple(paletteColorScheme(palette, dark = true, amoled = true), true, true))
                }
                add("STARRY" to Triple(StarryScheme, true, false))
            }
        assertEquals(10, variants.size)

        variants.forEach { (name, entry) ->
            val (scheme, dark, amoled) = entry
            val semantic = semanticColorsFor(scheme, dark = dark, amoled = amoled)
            val roles =
                listOf(
                    "positive" to semantic.positive,
                    "warning" to semantic.warning,
                    "danger" to semantic.danger,
                    "info" to semantic.info,
                    "important" to semantic.important,
                )
            roles.forEach { (roleName, role) ->
                val effectiveBg = role.container.compositeOver(scheme.background)
                val ratio = contrastRatio(role.onContainer, effectiveBg)
                assertTrue(
                    "$name $roleName contrast was $ratio (< 4.5)",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun `palette swatch checkmarks meet WCAG non-text contrast against every swatch stop`() {
        ThemePalette.entries.forEach { palette ->
            listOf(false, true).forEach { dark ->
                val check = paletteSwatchCheckColor(palette, dark = dark)
                val stops = paletteSwatchColors(palette, dark = dark)
                stops.forEachIndexed { idx, stop ->
                    val ratio = contrastRatio(check, stop)
                    assertTrue(
                        "$palette dark=$dark stop[$idx] checkmark contrast was $ratio (< 3.0)",
                        ratio >= 3.0,
                    )
                }
            }
        }
    }

    @Test
    fun `amoled schemes preserve surface container hierarchy, surfaceVariant alignment, and dynamic tint`() {
        val sampleDynamic =
            darkColorScheme(
                primary = Color(0xFFA0CAFD),
                surfaceContainerLowest = Color(0xFF0C1118),
                surfaceContainerLow = Color(0xFF141B24),
                surfaceContainer = Color(0xFF1A222E),
                surfaceContainerHigh = Color(0xFF242E3D),
                surfaceContainerHighest = Color(0xFF2F3A4D),
            )
        val dynamicAmoled = sampleDynamic.toDynamicAmoled()

        listOf(
            "TealAmoled" to TealAmoledScheme,
            "CobaltAmoled" to CobaltAmoledScheme,
            "MonochromeAmoled" to MonochromeAmoledScheme,
            "DynamicAmoled" to dynamicAmoled,
        ).forEach { (name, scheme) ->
            assertEquals("$name background must be pure black", Color.Black, scheme.background)
            assertEquals("$name surface must be pure black", Color.Black, scheme.surface)
            assertEquals("$name surfaceContainerLowest must be pure black", Color.Black, scheme.surfaceContainerLowest)
            assertEquals("$name surfaceVariant must equal surfaceContainerHigh", scheme.surfaceContainerHigh, scheme.surfaceVariant)

            val lumLowest = relativeLuminance(scheme.surfaceContainerLowest)
            val lumLow = relativeLuminance(scheme.surfaceContainerLow)
            val lumMid = relativeLuminance(scheme.surfaceContainer)
            val lumHigh = relativeLuminance(scheme.surfaceContainerHigh)
            val lumHighest = relativeLuminance(scheme.surfaceContainerHighest)

            assertTrue("$name low > lowest ($lumLow > $lumLowest)", lumLow > lumLowest)
            assertTrue("$name mid > low ($lumMid > $lumLow)", lumMid > lumLow)
            assertTrue("$name high > mid ($lumHigh > $lumMid)", lumHigh > lumMid)
            assertTrue("$name highest > high ($lumHighest > $lumHigh)", lumHighest > lumHigh)
        }

        // Dynamic AMOLED must preserve wall-paper chroma rather than flattening to neutral grey.
        listOf(
            dynamicAmoled.surfaceContainerLow,
            dynamicAmoled.surfaceContainer,
            dynamicAmoled.surfaceContainerHigh,
            dynamicAmoled.surfaceContainerHighest,
        ).forEach { container ->
            val chroma =
                maxOf(container.red, container.green, container.blue) -
                    minOf(container.red, container.green, container.blue)
            assertTrue("Dynamic AMOLED container should retain chroma (was $chroma)", chroma > 0.005f)
        }
    }

    private fun relativeLuminance(color: Color): Double {
        fun linear(c: Float): Double {
            val d = c.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }

    private fun contrastRatio(
        fg: Color,
        bg: Color,
    ): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
}

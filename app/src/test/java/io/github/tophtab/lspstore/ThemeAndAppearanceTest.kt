package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.ui.screens.settings.appearanceCapabilities
import io.github.tophtab.lspstore.ui.theme.StarryScheme
import io.github.tophtab.lspstore.ui.theme.paletteColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `default teal palette matches fish-tag light and dark colour tokens`() {
        val light = paletteColorScheme(ThemePalette.TEAL, dark = false, amoled = false)
        assertEquals(0xFF006950L, light.primary.value.toLong() ushr 32)
        assertEquals(0xFFA43E16L, light.secondary.value.toLong() ushr 32)
        assertEquals(0xFFF5F8F3L, light.background.value.toLong() ushr 32)
        assertEquals(0xFFFFFFFFL, light.surface.value.toLong() ushr 32)

        val dark = paletteColorScheme(ThemePalette.TEAL, dark = true, amoled = false)
        assertEquals(0xFF6CE4BBL, dark.primary.value.toLong() ushr 32)
        assertEquals(0xFFFF9965L, dark.secondary.value.toLong() ushr 32)
        assertEquals(0xFF0D1817L, dark.background.value.toLong() ushr 32)
        assertEquals(0xFF162624L, dark.surface.value.toLong() ushr 32)
    }

    @Test
    fun `starry palette disables theme mode and amoled while dynamic color can still override it`() {
        val starryCaps = appearanceCapabilities(
            palette = ThemePalette.STARRY,
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
            sdkInt = 34,
        )
        assertTrue(starryCaps.starryActive)
        assertFalse(starryCaps.themeModeEnabled)
        assertFalse(starryCaps.amoledEnabled)
        assertTrue(starryCaps.dynamicColorVisible)

        val dynamicOverride = appearanceCapabilities(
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
        val caps = appearanceCapabilities(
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
        val caps = appearanceCapabilities(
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
        val original = WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = 1L,
            library = LibraryBackup(schemaVersion = LibraryBackup.SCHEMA_VERSION),
            settings = SettingsBackup(
                themeMode = ThemeMode.DARK,
                themePalette = ThemePalette.STARRY,
            ),
        )
        val restored = WebDavBackup.decode(WebDavBackup.encode(original))
        assertEquals(ThemePalette.STARRY, restored.settings.themePalette)

        val legacyJson = WebDavBackup.encode(original)
            .replace("\"themePalette\": \"STARRY\",", "")
        val fromLegacy = WebDavBackup.decode(legacyJson)
        assertEquals(ThemePalette.TEAL, fromLegacy.settings.themePalette)
    }
}

package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavBackupTest {
    private fun sample() =
        WebDavBackup(
            schemaVersion = WebDavBackup.SCHEMA_VERSION,
            exportedAt = 1_700_000_000_000L,
            library =
                LibraryBackup(
                    schemaVersion = LibraryBackup.SCHEMA_VERSION,
                    exportedAt = 1_700_000_000_000L,
                    favourites = listOf("com.example.a", "com.example.b"),
                    ignoredModules = listOf("com.example.hidden"),
                    links = mapOf("com.installed" to "com.example.a"),
                    variantStates =
                        mapOf(
                            "com.example.a" to
                                ModuleVariantState(
                                    status = ModuleVariantState.Status.TRUSTED,
                                    updatedAt = 42L,
                                ),
                        ),
                ),
            settings =
                SettingsBackup(
                    onboardingComplete = true,
                    rootInstall = true,
                    themeMode = ThemeMode.DARK,
                    amoled = false,
                    dynamicColor = true,
                    preferredMirror = "https://mirror.example/",
                    downloadMirror = "hk_gh_proxy_org",
                    customDownloadMirror = "https://custom.example/{url}",
                    translation =
                        TranslationSettings(
                            provider = TranslationProvider.DEEPL,
                            autoTranslate = true,
                            deeplKey = "deepl-key",
                            libreUrl = "https://libre.example/",
                            libreKey = "libre-key",
                            microsoftKey = "ms-key",
                            microsoftRegion = "westeurope",
                        ),
                    maxConcurrentDownloads = 4,
                    downloadRetentionWeeks = 2,
                    backgroundCheck = true,
                    checkIntervalHours = 12,
                    wifiOnly = true,
                    autoUpdateRoot = true,
                    hideLauncherIcon = true,
                    exploreMode = ExploreMode.ADD_TAB,
                    exploreCooldownDays = 14,
                ),
        )

    @Test
    fun `round trip keeps library settings and translation keys`() {
        val restored = WebDavBackup.decode(WebDavBackup.encode(sample()))

        assertEquals(sample(), restored)
        assertEquals("deepl-key", restored.settings.translation.deeplKey)
        assertEquals(listOf("com.example.a", "com.example.b"), restored.library.favourites)
    }

    @Test
    fun `device-specific settings are absent from the document`() {
        val text = WebDavBackup.encode(sample())

        assertFalse(text.contains("downloadLocation"))
        assertFalse(text.contains("download_location"))
        assertFalse(text.contains("downloadMirrorOrder"))
        assertFalse(text.contains("download_mirror_order"))
        assertFalse(text.contains("notifiedUpdateSignature"))
        assertFalse(text.contains("webdav"))
    }

    @Test
    fun `legacy update switches normalise to one mode`() {
        // Auto install wins over a stale background flag, but needs root.
        assertEquals(
            UpdateMode.AUTO_ROOT,
            SettingsBackup(rootInstall = true, backgroundCheck = false, autoUpdateRoot = true).updateMode,
        )
        assertEquals(
            UpdateMode.NOTIFY,
            SettingsBackup(rootInstall = true, backgroundCheck = true, autoUpdateRoot = false).updateMode,
        )
        assertEquals(
            UpdateMode.NOTIFY,
            SettingsBackup(rootInstall = false, backgroundCheck = true, autoUpdateRoot = true).updateMode,
        )
        assertEquals(
            UpdateMode.OFF,
            SettingsBackup(rootInstall = false, backgroundCheck = false, autoUpdateRoot = true).updateMode,
        )
        assertEquals(
            UpdateMode.AUTO_ROOT,
            SettingsBackup(
                installMode = io.github.tophtab.lspstore.domain.model.InstallMode.SHIZUKU,
                backgroundCheck = false,
                autoUpdateRoot = true,
            ).updateMode,
        )
    }

    @Test
    fun `content hash ignores both timestamps`() {
        val first = sample().copy(exportedAt = 1L)
        val second =
            sample().copy(
                exportedAt = 2L,
                library = sample().library.copy(exportedAt = 99L),
            )

        assertEquals(first.contentHash(), second.contentHash())
        assertNotEquals(
            first.contentHash(),
            first.copy(settings = first.settings.copy(themeMode = ThemeMode.LIGHT)).contentHash(),
        )
    }

    @Test
    fun `content hash ignores device-confirmation fields stripped by portable`() {
        val withSignature =
            sample().copy(
                library =
                    sample().library.copy(
                        variantStates =
                            mapOf(
                                "com.example.a" to
                                    ModuleVariantState(
                                        status = ModuleVariantState.Status.TRUSTED,
                                        signature = VariantSignature(abi = "arm64-v8a"),
                                        updatedAt = 42L,
                                    ),
                            ),
                    ),
            )

        assertEquals(sample().contentHash(), withSignature.contentHash())
    }

    @Test
    fun `nested hashes are stable and distinct`() {
        val library = sample().library
        val settings = sample().settings

        assertEquals(WebDavBackup.libraryHash(library), WebDavBackup.libraryHash(library.copy(exportedAt = 5L)))
        assertNotEquals(
            WebDavBackup.libraryHash(library),
            WebDavBackup.libraryHash(library.copy(favourites = emptyList())),
        )
        assertNotEquals(
            WebDavBackup.settingsHash(settings),
            WebDavBackup.settingsHash(settings.copy(amoled = true)),
        )
    }

    @Test
    fun `a document from a newer schema is rejected`() {
        val encoded =
            WebDavBackup.encode(
                sample().copy(schemaVersion = WebDavBackup.SCHEMA_VERSION + 1),
            )

        val error =
            assertThrows(LibraryBackupException::class.java) {
                WebDavBackup.decode(encoded)
            }
        assertEquals(LibraryBackupException.Problem.UNSUPPORTED_VERSION, error.problem)
    }

    @Test
    fun `a document without a schema version or settings is rejected`() {
        val missingVersion =
            assertThrows(LibraryBackupException::class.java) {
                WebDavBackup.decode("""{"library":{"schemaVersion":1},"settings":{}}""")
            }
        assertEquals(LibraryBackupException.Problem.MALFORMED, missingVersion.problem)

        val missingSettings =
            assertThrows(LibraryBackupException::class.java) {
                WebDavBackup.decode("""{"schemaVersion":1,"library":{"schemaVersion":1}}""")
            }
        assertEquals(LibraryBackupException.Problem.MALFORMED, missingSettings.problem)

        val garbage =
            assertThrows(LibraryBackupException::class.java) {
                WebDavBackup.decode("not a backup")
            }
        assertEquals(LibraryBackupException.Problem.MALFORMED, garbage.problem)
    }

    @Test
    fun `unknown keys are ignored`() {
        val encoded =
            WebDavBackup
                .encode(sample())
                .replaceFirst("{", "{\n  \"futureField\": [1, 2],")

        assertEquals(sample(), WebDavBackup.decode(encoded))
        assertTrue(encoded.contains("futureField"))
    }

    @Test
    fun `older settings backup without explore or download mirror fields falls back to defaults`() {
        val encoded =
            WebDavBackup
                .encode(sample())
                .replace(Regex(""",\s*"exploreMode":\s*"ADD_TAB""""), "")
                .replace(Regex(""",\s*"exploreCooldownDays":\s*14"""), "")
                .replace(Regex(""",\s*"downloadMirror":\s*"hk_gh_proxy_org""""), "")
                .replace(Regex(""",\s*"customDownloadMirror":\s*"https://custom\.example/\{url\}""""), "")

        val restored = WebDavBackup.decode(encoded)
        assertEquals(ExploreMode.OFF, restored.settings.exploreMode)
        assertEquals(7, restored.settings.exploreCooldownDays)
        assertEquals("", restored.settings.downloadMirror)
        assertEquals("", restored.settings.customDownloadMirror)
    }

    @Test
    fun `settings normalization clamps out-of-range fields and stabilizes hashes`() {
        val raw =
            SettingsBackup(
                rootInstall = false,
                maxConcurrentDownloads = 99,
                downloadRetentionWeeks = 999,
                backgroundCheck = true,
                autoUpdateRoot = true,
                checkIntervalHours = 0,
                exploreCooldownDays = -5,
                translation =
                    TranslationSettings(
                        provider = TranslationProvider.LIBRE_TRANSLATE,
                        libreUrl = "  https://libre.example/  ",
                        libreKey = "  secret  ",
                    ),
            )
        val normalized = raw.normalized()
        assertEquals(5, normalized.maxConcurrentDownloads)
        assertEquals(-1, normalized.downloadRetentionWeeks)
        assertEquals(UpdateMode.NOTIFY, normalized.updateMode)
        assertEquals(1, normalized.checkIntervalHours)
        assertEquals(1, normalized.exploreCooldownDays)
        assertEquals("https://libre.example/", normalized.translation.libreUrl)
        assertEquals("secret", normalized.translation.libreKey)
        assertEquals(WebDavBackup.settingsHash(raw), WebDavBackup.settingsHash(normalized))
        assertEquals(
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = raw)),
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = normalized)),
        )
    }

    @Test
    fun `device-local onboarding install mode and autoUpdateRoot normalize out of hashes`() {
        val rootDevice =
            SettingsBackup(
                onboardingComplete = true,
                rootInstall = true,
                installMode = InstallMode.ROOT,
                themeMode = ThemeMode.DARK,
                backgroundCheck = true,
                checkIntervalHours = 12,
                wifiOnly = true,
                autoUpdateRoot = true,
            )
        val shizukuLegacyDevice =
            SettingsBackup(
                onboardingComplete = false,
                rootInstall = false,
                installMode = InstallMode.SHIZUKU,
                themeMode = ThemeMode.DARK,
                backgroundCheck = false,
                checkIntervalHours = 12,
                wifiOnly = true,
                autoUpdateRoot = true,
            )
        val systemDevice =
            SettingsBackup(
                onboardingComplete = true,
                rootInstall = false,
                installMode = InstallMode.SYSTEM,
                themeMode = ThemeMode.DARK,
                backgroundCheck = true,
                checkIntervalHours = 12,
                wifiOnly = true,
                autoUpdateRoot = false,
            )

        val normalized = rootDevice.normalized()
        assertFalse(normalized.onboardingComplete)
        assertFalse(normalized.rootInstall)
        assertEquals(null, normalized.installMode)
        assertFalse(normalized.autoUpdateRoot)
        assertTrue(normalized.backgroundCheck)

        assertEquals(normalized, shizukuLegacyDevice.normalized())
        assertEquals(normalized, systemDevice.normalized())
        assertEquals(WebDavBackup.settingsHash(rootDevice), WebDavBackup.settingsHash(systemDevice))
        assertEquals(WebDavBackup.settingsHash(rootDevice), WebDavBackup.settingsHash(shizukuLegacyDevice))
        assertEquals(
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = rootDevice)),
            WebDavBackup.contentHash(WebDavBackup(library = LibraryBackup(), settings = systemDevice)),
        )
        assertNotEquals(
            WebDavBackup.settingsHash(systemDevice),
            WebDavBackup.settingsHash(systemDevice.copy(backgroundCheck = false)),
        )
    }
}

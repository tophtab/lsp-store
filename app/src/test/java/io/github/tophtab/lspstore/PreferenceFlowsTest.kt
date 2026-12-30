package io.github.tophtab.lspstore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.repository.decodedField
import io.github.tophtab.lspstore.data.webdav.CredentialStore
import io.github.tophtab.lspstore.data.webdav.ENCRYPTED_SECRET_PREFIX
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class PreferenceFlowsTest {
    @get:Rule val tempFolder = TemporaryFolder()

    private class FakeCredentialStore : CredentialStore {
        var invalidated = false

        override fun encrypt(plaintext: String): String = Base64.getEncoder().encodeToString("cipher:${plaintext.reversed()}".toByteArray(Charsets.UTF_8))

        override fun decrypt(stored: String): String? {
            if (invalidated) return null
            val decoded =
                runCatching {
                    String(Base64.getDecoder().decode(stored), Charsets.UTF_8)
                }.getOrNull() ?: return null
            return decoded.takeIf { it.startsWith("cipher:") }?.removePrefix("cipher:")?.reversed()
        }
    }

    @Test
    fun `unrelated preference writes neither decode nor notify a field`() =
        runTest {
            val field = stringPreferencesKey("variant_state")
            val favourites = stringPreferencesKey("favourites")
            val recent = stringPreferencesKey("recently_viewed")
            val preferences = MutableSharedFlow<androidx.datastore.preferences.core.Preferences>()
            val decoded = mutableListOf<String?>()
            val received = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                preferences
                    .decodedField(field) { raw ->
                        decoded += raw
                        raw.orEmpty()
                    }.collect { received += it }
            }

            preferences.emit(preferencesOf(field to "state"))
            preferences.emit(preferencesOf(field to "state", favourites to "one"))
            preferences.emit(preferencesOf(field to "state", favourites to "one", recent to "two"))
            assertEquals(listOf("state"), decoded)
            assertEquals(listOf("state"), received)

            preferences.emit(preferencesOf(field to "new state"))
            preferences.emit(preferencesOf())
            preferences.emit(preferencesOf(recent to "three"))
            assertEquals(listOf("state", "new state", null), decoded)
            assertEquals(listOf("state", "new state", ""), received)
        }

    @Test
    fun `settings repository deduplicates unrelated writes and defers legacy starry sync`() =
        runTest {
            val mutex = Mutex()
            val state = MutableStateFlow(emptyPreferences())
            val store =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = state

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = mutex.withLock { transform(state.value.toMutablePreferences()).also { state.value = it } }
                }
            val legacyStarry = mutableListOf<Boolean>()
            val repo = SettingsRepositoryImpl(store, readLegacyStarry = { false }, writeLegacyStarry = { legacyStarry += it })

            val modes = mutableListOf<ThemeMode>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.themeMode.collect { modes += it } }
            repo.setRootInstall(true)
            repo.setMaxConcurrentDownloads(4)
            assertEquals(listOf(ThemeMode.SYSTEM), modes)
            repo.setThemeMode(ThemeMode.DARK)
            assertEquals(listOf(ThemeMode.SYSTEM, ThemeMode.DARK), modes)
            job.cancel()

            assertFalse(repo.restoreBackupIfUnchanged(SettingsBackup(themePalette = ThemePalette.STARRY), "wrong-hash"))
            assertTrue(legacyStarry.isEmpty())

            repo.restoreBackup(SettingsBackup(themePalette = ThemePalette.STARRY, maxConcurrentDownloads = 99, checkIntervalHours = 0))
            assertEquals(listOf(true), legacyStarry)
            assertEquals(5, repo.maxConcurrentDownloads.first())
            assertEquals(1, repo.checkIntervalHours.first())
        }

    @Test
    fun `translation keys are encrypted at rest, migrated from legacy plaintext, and fail closed`() =
        runTest {
            val deeplPref = stringPreferencesKey("deepl_key")
            val librePref = stringPreferencesKey("libre_key")
            val msPref = stringPreferencesKey("microsoft_key")
            val mutex = Mutex()
            val state = MutableStateFlow(emptyPreferences())
            val store =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = state

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = mutex.withLock { transform(state.value.toMutablePreferences()).also { state.value = it } }
                }
            val credentials = FakeCredentialStore()
            val repo =
                SettingsRepositoryImpl(
                    dataStore = store,
                    readLegacyStarry = { false },
                    writeLegacyStarry = {},
                    credentials = credentials,
                )

            val expected =
                TranslationSettings(
                    provider = TranslationProvider.DEEPL,
                    autoTranslate = true,
                    deeplKey = "deepl-secret",
                    libreUrl = "https://libre.example.com",
                    libreKey = "libre-secret",
                    microsoftKey = "ms-secret",
                    microsoftRegion = "eastus",
                )
            repo.setTranslationSettings(expected)

            val rawAfterSave = state.value
            for ((key, plain) in listOf(Pair(deeplPref, "deepl-secret"), Pair(librePref, "libre-secret"), Pair(msPref, "ms-secret"))) {
                val stored = rawAfterSave[key].orEmpty()
                assertTrue(stored.startsWith(ENCRYPTED_SECRET_PREFIX))
                assertFalse(plain in stored)
            }
            assertEquals(expected, repo.translationSettings.first())
            assertEquals(expected, repo.backupSnapshot().translation)

            val restored = expected.copy(deeplKey = "backup-deepl", libreKey = "", microsoftKey = "backup-ms")
            repo.restoreBackup(SettingsBackup(translation = restored))
            assertTrue(state.value[deeplPref].orEmpty().startsWith(ENCRYPTED_SECRET_PREFIX))
            assertEquals("", state.value[librePref])
            assertTrue(state.value[msPref].orEmpty().startsWith(ENCRYPTED_SECRET_PREFIX))
            assertEquals(restored, repo.translationSettings.first())

            // Legacy plaintext values are returned intact and transparently migrated to ciphertext.
            state.value =
                preferencesOf(
                    deeplPref to "legacy-deepl",
                    librePref to "legacy-libre",
                    msPref to "legacy-ms",
                )
            val migratedRead = repo.translationSettings.first()
            assertEquals("legacy-deepl", migratedRead.deeplKey)
            assertEquals("legacy-libre", migratedRead.libreKey)
            assertEquals("legacy-ms", migratedRead.microsoftKey)
            assertTrue(state.value[deeplPref].orEmpty().startsWith(ENCRYPTED_SECRET_PREFIX))
            assertTrue(state.value[librePref].orEmpty().startsWith(ENCRYPTED_SECRET_PREFIX))
            assertTrue(state.value[msPref].orEmpty().startsWith(ENCRYPTED_SECRET_PREFIX))

            // Invalidated keystore fails closed to empty strings without crashing.
            credentials.invalidated = true
            val invalidatedRead = repo.translationSettings.first()
            assertEquals("", invalidatedRead.deeplKey)
            assertEquals("", invalidatedRead.libreKey)
            assertEquals("", invalidatedRead.microsoftKey)
            assertEquals("", repo.backupSnapshot().translation.deeplKey)
        }

    @Test
    fun `disk backed datastore writes no plaintext translation key markers`() =
        runBlocking {
            val pbFile = File(tempFolder.newFolder("datastore"), "settings.preferences_pb")
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            try {
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = scope,
                        produceFile = { pbFile },
                    )
                val repo =
                    SettingsRepositoryImpl(
                        dataStore = dataStore,
                        readLegacyStarry = { false },
                        writeLegacyStarry = {},
                        credentials = FakeCredentialStore(),
                    )
                val settings =
                    TranslationSettings(
                        deeplKey = "TEST_DEEPL_KEY_MARKER",
                        libreKey = "TEST_LIBRE_KEY_MARKER",
                        microsoftKey = "TEST_MS_KEY_MARKER",
                    )
                repo.setTranslationSettings(settings)

                val rawBytes = Files.readAllBytes(pbFile.toPath())
                val rawText = String(rawBytes, Charsets.ISO_8859_1)
                assertFalse("TEST_DEEPL_KEY_MARKER" in rawText)
                assertFalse("TEST_LIBRE_KEY_MARKER" in rawText)
                assertFalse("TEST_MS_KEY_MARKER" in rawText)

                val readBack = repo.translationSettings.first()
                assertEquals("TEST_DEEPL_KEY_MARKER", readBack.deeplKey)
                assertEquals("TEST_LIBRE_KEY_MARKER", readBack.libreKey)
                assertEquals("TEST_MS_KEY_MARKER", readBack.microsoftKey)
            } finally {
                scope.cancel()
            }
        }
}

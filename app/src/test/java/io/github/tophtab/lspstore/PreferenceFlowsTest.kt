package io.github.tophtab.lspstore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.repository.decodedField
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreferenceFlowsTest {
    @Test
    fun `unrelated preference writes neither decode nor notify a field`() = runTest {
        val field = stringPreferencesKey("variant_state")
        val favourites = stringPreferencesKey("favourites")
        val recent = stringPreferencesKey("recently_viewed")
        val preferences = MutableSharedFlow<androidx.datastore.preferences.core.Preferences>()
        val decoded = mutableListOf<String?>()
        val received = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            preferences.decodedField(field) { raw ->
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
    fun `settings repository deduplicates unrelated writes and defers legacy starry sync`() = runTest {
        val mutex = Mutex()
        val state = MutableStateFlow(emptyPreferences())
        val store = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = state
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                mutex.withLock { transform(state.value.toMutablePreferences()).also { state.value = it } }
        }
        val legacyStarry = mutableListOf<Boolean>()
        val repo = SettingsRepositoryImpl(store, readLegacyStarry = { false }, writeLegacyStarry = { legacyStarry += it })

        val modes = mutableListOf<ThemeMode>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.themeMode.collect { modes += it } }
        repo.setRootInstall(true)
        assertEquals(emptySet<Int>(), repo.installTargetUsers.first())
        repo.setInstallTargetUsers(setOf(0, 10, -1))
        assertEquals(setOf(0, 10), repo.installTargetUsers.first())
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
}

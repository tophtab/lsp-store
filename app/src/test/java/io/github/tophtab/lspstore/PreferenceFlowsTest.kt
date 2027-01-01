package io.github.tophtab.lspstore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.repository.decodedField
import io.github.tophtab.lspstore.data.webdav.AndroidWebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.CredentialStore
import io.github.tophtab.lspstore.data.webdav.ENCRYPTED_SECRET_PREFIX
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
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
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.security.InvalidKeyException
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalCoroutinesApi::class)
class PreferenceFlowsTest {
    @get:Rule val tempFolder = TemporaryFolder()

    private class FakeCredentialStore(
        private val latencyMs: Long = 0L,
        private val mainThreadName: String? = null,
    ) : CredentialStore {
        var invalidated = false
        val encryptCalls = AtomicInteger(0)
        val decryptCalls = AtomicInteger(0)
        val encryptThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val decryptThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val mainThreadCryptoNanos = AtomicLong(0L)

        override fun encrypt(plaintext: String): String {
            encryptCalls.incrementAndGet()
            return measureCrypto(encryptThreads) {
                Base64.getEncoder().encodeToString("cipher:${plaintext.reversed()}".toByteArray(Charsets.UTF_8))
            }
        }

        override fun decrypt(stored: String): String? {
            decryptCalls.incrementAndGet()
            return measureCrypto(decryptThreads) {
                if (invalidated) return@measureCrypto null
                val decoded =
                    runCatching {
                        String(Base64.getDecoder().decode(stored), Charsets.UTF_8)
                    }.getOrNull() ?: return@measureCrypto null
                decoded.takeIf { it.startsWith("cipher:") }?.removePrefix("cipher:")?.reversed()
            }
        }

        private inline fun <T> measureCrypto(
            threads: MutableList<String>,
            block: () -> T,
        ): T {
            val threadName = Thread.currentThread().name
            threads += threadName
            val start = System.nanoTime()
            if (latencyMs > 0L) Thread.sleep(latencyMs)
            return try {
                block()
            } finally {
                if (mainThreadName != null && threadName.startsWith(mainThreadName)) {
                    mainThreadCryptoNanos.addAndGet(System.nanoTime() - start)
                }
            }
        }
    }

    private fun inMemoryDataStore(initial: Preferences = emptyPreferences()): DataStore<Preferences> {
        val mutex = Mutex()
        val state = MutableStateFlow(initial)
        return object : DataStore<Preferences> {
            override val data: Flow<Preferences> = state

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = mutex.withLock { transform(state.value.toMutablePreferences()).also { state.value = it } }
        }
    }

    private fun newSingleThreadDispatcher(name: String) =
        Executors
            .newSingleThreadExecutor { runnable ->
                Thread(runnable, name).apply { isDaemon = true }
            }.asCoroutineDispatcher()

    private fun newAesKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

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
            repo.setInstallMode(InstallMode.ROOT)
            assertEquals(InstallMode.ROOT, repo.installMode.first())
            repo.setInstallMode(InstallMode.SHIZUKU)
            assertEquals(InstallMode.SHIZUKU, repo.installMode.first())
            repo.setInstallMode(InstallMode.SYSTEM)
            assertEquals(InstallMode.SYSTEM, repo.installMode.first())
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

    @Test
    fun `unrelated preference writes do not re-decrypt or re-emit translationSettings`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val credentials = FakeCredentialStore()
            val repo =
                SettingsRepositoryImpl(
                    dataStore = inMemoryDataStore(),
                    readLegacyStarry = { false },
                    writeLegacyStarry = {},
                    credentials = credentials,
                    ioDispatcher = dispatcher,
                )
            val initial =
                TranslationSettings(
                    provider = TranslationProvider.DEEPL,
                    deeplKey = "deepl-secret",
                )
            repo.setTranslationSettings(initial)
            credentials.decryptCalls.set(0)

            val received = mutableListOf<TranslationSettings>()
            val job = backgroundScope.launch(dispatcher) { repo.translationSettings.collect { received += it } }
            assertEquals(listOf(initial), received)
            assertEquals(1, credentials.decryptCalls.get())

            repo.setInstallMode(InstallMode.ROOT)
            repo.setThemeMode(ThemeMode.DARK)
            repo.setWifiOnly(true)
            repo.setMaxConcurrentDownloads(4)

            assertEquals(1, received.size)
            assertEquals(1, credentials.decryptCalls.get())

            val updated = initial.copy(autoTranslate = true)
            repo.setTranslationSettings(updated)
            assertEquals(listOf(initial, updated), received)
            job.cancel()
        }

    @Test
    fun `translation read write and backup restore run crypto on IO dispatcher`() =
        runBlocking {
            val mainDispatcher = newSingleThreadDispatcher("test-main")
            val ioDispatcher = newSingleThreadDispatcher("test-io")
            try {
                val credentials = FakeCredentialStore(mainThreadName = "test-main")
                val repo =
                    SettingsRepositoryImpl(
                        dataStore = inMemoryDataStore(),
                        readLegacyStarry = { false },
                        writeLegacyStarry = {},
                        credentials = credentials,
                        ioDispatcher = ioDispatcher,
                    )
                val settings =
                    TranslationSettings(
                        provider = TranslationProvider.DEEPL,
                        autoTranslate = true,
                        deeplKey = "deepl-secret",
                        libreKey = "libre-secret",
                        microsoftKey = "ms-secret",
                    )

                withContext(mainDispatcher) {
                    repo.setTranslationSettings(settings)
                    assertEquals(settings, repo.translationSettings.first())
                    val snapshot = repo.backupSnapshot()
                    repo.restoreBackup(snapshot)
                    val hash = WebDavBackup.settingsHash(snapshot)
                    assertTrue(repo.restoreBackupIfUnchanged(snapshot, hash))
                }

                assertTrue(credentials.encryptThreads.isNotEmpty())
                assertTrue(credentials.decryptThreads.isNotEmpty())
                assertTrue(credentials.encryptThreads.all { it.startsWith("test-io") })
                assertTrue(credentials.decryptThreads.all { it.startsWith("test-io") })
                assertEquals(0L, credentials.mainThreadCryptoNanos.get())
            } finally {
                mainDispatcher.close()
                ioDispatcher.close()
            }
        }

    @Test
    fun `AndroidWebDavCredentialStore caches SecretKey and clears cache on cipher failure`() {
        val key1 = newAesKey()
        val key2 = newAesKey()
        var activeKey: SecretKey = key1
        var loadCount = 0
        val store =
            AndroidWebDavCredentialStore(
                loadSecretKey = {
                    loadCount++
                    activeKey
                },
            )

        val encryptedA = store.encrypt("secret-a")
        val encryptedB = store.encrypt("secret-b")
        assertEquals("secret-a", store.decrypt(encryptedA))
        assertEquals("secret-b", store.decrypt(encryptedB))
        assertEquals(1, loadCount)

        // Cipher.doFinal failure (wrong key / AEADBadTagException) clears the cached key.
        val encryptedWithKey2 = AndroidWebDavCredentialStore(loadSecretKey = { key2 }).encrypt("secret-2")
        assertNull(store.decrypt(encryptedWithKey2))
        assertEquals(1, loadCount)

        activeKey = key2
        assertEquals("secret-2", store.decrypt(encryptedWithKey2))
        assertEquals(2, loadCount)

        // Cipher.init failure during encrypt also clears the cached key so the next call reloads.
        var encryptLoads = 0
        val badKey = SecretKeySpec(ByteArray(3), "AES")
        val recoveringStore =
            AndroidWebDavCredentialStore(
                loadSecretKey = {
                    encryptLoads++
                    if (encryptLoads == 1) badKey else key1
                },
            )
        assertThrows(InvalidKeyException::class.java) {
            recoveringStore.encrypt("secret-c")
        }
        assertEquals(1, encryptLoads)
        val recovered = recoveringStore.encrypt("secret-c")
        assertEquals(2, encryptLoads)
        assertEquals("secret-c", recoveringStore.decrypt(recovered))
        assertEquals(2, encryptLoads)
    }

    @Test
    fun `benchmark unrelated writes trigger zero decrypts and zero main thread crypto blocking`() =
        runBlocking {
            val mainDispatcher = newSingleThreadDispatcher("bench-main")
            val ioDispatcher = newSingleThreadDispatcher("bench-io")
            try {
                val credentials = FakeCredentialStore(latencyMs = 2L, mainThreadName = "bench-main")
                val repo =
                    SettingsRepositoryImpl(
                        dataStore = inMemoryDataStore(),
                        readLegacyStarry = { false },
                        writeLegacyStarry = {},
                        credentials = credentials,
                        ioDispatcher = ioDispatcher,
                    )
                val base =
                    TranslationSettings(
                        provider = TranslationProvider.DEEPL,
                        autoTranslate = false,
                        deeplKey = "deepl-secret",
                        libreUrl = "https://libre.example.com",
                        libreKey = "libre-secret",
                        microsoftKey = "ms-secret",
                        microsoftRegion = "eastus",
                    )
                repo.setTranslationSettings(base)

                val collector1Ready = CompletableDeferred<Unit>()
                val collector2Ready = CompletableDeferred<Unit>()
                val collector1Done = CompletableDeferred<Unit>()
                val collector2Done = CompletableDeferred<Unit>()
                val collector1Emissions = AtomicInteger(0)
                val collector2Emissions = AtomicInteger(0)

                val job1 =
                    launch(mainDispatcher) {
                        repo.translationSettings.collect { value ->
                            collector1Emissions.incrementAndGet()
                            collector1Ready.complete(Unit)
                            if (value.deeplKey == "deepl-secret-5") collector1Done.complete(Unit)
                        }
                    }
                val job2 =
                    launch(mainDispatcher) {
                        repo.translationSettings.collect { value ->
                            collector2Emissions.incrementAndGet()
                            collector2Ready.complete(Unit)
                            if (value.deeplKey == "deepl-secret-5") collector2Done.complete(Unit)
                        }
                    }

                collector1Ready.await()
                collector2Ready.await()
                credentials.decryptCalls.set(0)
                credentials.encryptCalls.set(0)
                credentials.mainThreadCryptoNanos.set(0L)

                withContext(mainDispatcher) {
                    repeat(20) { i ->
                        when (i % 4) {
                            0 -> repo.setInstallMode(if (i % 2 == 0) InstallMode.ROOT else InstallMode.SYSTEM)
                            1 -> repo.setWifiOnly(i % 2 == 1)
                            2 -> repo.setMaxConcurrentDownloads((i % 5) + 1)
                            else -> repo.setThemeMode(if (i % 2 == 0) ThemeMode.DARK else ThemeMode.LIGHT)
                        }
                    }
                }
                assertEquals(0, credentials.decryptCalls.get())
                assertEquals(1, collector1Emissions.get())
                assertEquals(1, collector2Emissions.get())

                withContext(mainDispatcher) {
                    for (edit in 1..5) {
                        repo.setTranslationSettings(base.copy(deeplKey = "deepl-secret-$edit"))
                    }
                }
                collector1Done.await()
                collector2Done.await()

                assertEquals(15, credentials.encryptCalls.get())
                assertEquals(0L, credentials.mainThreadCryptoNanos.get())
                job1.cancel()
                job2.cancel()
            } finally {
                mainDispatcher.close()
                ioDispatcher.close()
            }
        }

    @Test
    fun `webdav baselineEtag persists across password edits and clears on endpoint change`() =
        runTest {
            val repo = SettingsRepositoryImpl(inMemoryDataStore(), readLegacyStarry = { false }, writeLegacyStarry = {})
            repo.saveWebDavConfig(
                serverUrl = "https://dav.example.com/dav/",
                username = "user",
                encryptedPassword = "enc-1",
                configFingerprint = "fp-1",
                configLocalHash = "local-1",
            )
            repo.setWebDavSyncState(
                WebDavSyncState(
                    configFingerprint = "fp-1",
                    configLocalHash = "local-1",
                    baselineHash = "hash-1",
                    baselineEtag = "\"etag-1\"",
                    lastSuccessAt = 1_000L,
                ),
            )
            assertEquals("\"etag-1\"", repo.webDavSyncState.first().baselineEtag)

            // Password-only edit keeps fingerprint and baselineEtag.
            repo.saveWebDavConfig(
                serverUrl = "https://dav.example.com/dav/",
                username = "user",
                encryptedPassword = "enc-2",
                configFingerprint = "fp-1",
                configLocalHash = "local-2",
            )
            val afterPasswordEdit = repo.webDavSyncState.first()
            assertEquals("hash-1", afterPasswordEdit.baselineHash)
            assertEquals("\"etag-1\"", afterPasswordEdit.baselineEtag)

            // Endpoint change clears baselineHash and baselineEtag.
            repo.saveWebDavConfig(
                serverUrl = "https://other.example.com/dav/",
                username = "user",
                encryptedPassword = "enc-3",
                configFingerprint = "fp-2",
                configLocalHash = "local-3",
            )
            val afterEndpointChange = repo.webDavSyncState.first()
            assertEquals("", afterEndpointChange.baselineHash)
            assertEquals("", afterEndpointChange.baselineEtag)
        }
}

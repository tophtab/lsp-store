package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.ui.screens.about.DiagnosticsSnapshot
import io.github.tophtab.lspstore.ui.screens.about.loadDiagnosticsSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class AboutDiagnosticsTest {
    @Test
    fun usesCachedIndexWithoutTriggeringNetworkSync() =
        runTest {
            val fixture = Fixture()
            fixture.modules.cached = listOf(uiModule("a"), uiModule("b"), uiModule("c"))
            fixture.modules.cacheSize = { 4_096L }
            fixture.installed.modules = {
                listOf(
                    uiInstalled("mod.xposed.1", xposed = true),
                    uiInstalled("mod.regular", xposed = false),
                    uiInstalled("mod.xposed.2", xposed = true),
                )
            }
            fixture.downloadsSize = { 8_192L }

            val snapshot = fixture.load(ioDispatcher = StandardTestDispatcher(testScheduler))

            assertEquals(1, fixture.modules.cacheReads)
            assertEquals(0, fixture.modules.indexCalls)
            assertEquals(2, snapshot.installedModules)
            assertEquals(3, snapshot.repoModules)
            assertEquals(4_096L, snapshot.indexCacheSize)
            assertEquals(8_192L, snapshot.downloadsSize)
            assertEquals(ThemeMode.DARK.name, snapshot.theme)
            assertEquals(InstallMode.ROOT.name, snapshot.installMode)
            assertEquals(TranslationProvider.DEEPL.name, snapshot.translationProvider)
        }

    @Test
    fun startsAllSevenReadsConcurrently() =
        runTest {
            val started = mutableSetOf<String>()
            val themeGate = CompletableDeferred<ThemeMode>()
            val installModeGate = CompletableDeferred<InstallMode>()
            val translationGate = CompletableDeferred<TranslationSettings>()
            val installedGate = CompletableDeferred<List<InstalledModule>>()
            val repoGate = CompletableDeferred<List<Module>?>()
            val downloadsGate = CompletableDeferred<Long>()

            val fixture = Fixture()
            fixture.themeFlow =
                flow {
                    started += "theme"
                    emit(themeGate.await())
                }
            fixture.installModeFlow =
                flow {
                    started += "installMode"
                    emit(installModeGate.await())
                }
            fixture.translationFlow =
                flow {
                    started += "translation"
                    emit(translationGate.await())
                }
            fixture.installed.modules = {
                started += "installed"
                installedGate.await()
            }
            fixture.modules.readCached = {
                started += "repo"
                repoGate.await()
            }
            fixture.downloadsSize = {
                started += "downloads"
                downloadsGate.await()
            }
            fixture.modules.cacheSize = {
                started += "cacheSize"
                512L
            }

            var result: DiagnosticsSnapshot? = null
            val job = launch { result = fixture.load(ioDispatcher = StandardTestDispatcher(testScheduler)) }
            runCurrent()

            assertEquals(
                setOf("theme", "installMode", "translation", "installed", "repo", "downloads", "cacheSize"),
                started,
            )
            assertFalse(job.isCompleted)

            themeGate.complete(ThemeMode.LIGHT)
            installModeGate.complete(InstallMode.SHIZUKU)
            translationGate.complete(TranslationSettings(provider = TranslationProvider.MICROSOFT))
            installedGate.complete(listOf(uiInstalled("mod.1", xposed = true)))
            repoGate.complete(listOf(uiModule("repo.1"), uiModule("repo.2")))
            downloadsGate.complete(1_024L)
            job.join()

            val snapshot = requireNotNull(result)
            assertEquals(1, snapshot.installedModules)
            assertEquals(2, snapshot.repoModules)
            assertEquals(512L, snapshot.indexCacheSize)
            assertEquals(1_024L, snapshot.downloadsSize)
            assertEquals(ThemeMode.LIGHT.name, snapshot.theme)
            assertEquals(InstallMode.SHIZUKU.name, snapshot.installMode)
            assertEquals(TranslationProvider.MICROSOFT.name, snapshot.translationProvider)
        }

    @Test
    fun runsCacheSizeBytesOnInjectedIoDispatcher() =
        runTest {
            val callerThread = Thread.currentThread().name
            var cacheSizeThread: String? = null
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "diagnostics-io-test")
                }
            val ioDispatcher = executor.asCoroutineDispatcher()
            try {
                val fixture = Fixture()
                fixture.modules.cacheSize = {
                    cacheSizeThread = Thread.currentThread().name
                    2_048L
                }

                val snapshot = fixture.load(ioDispatcher = ioDispatcher)

                assertTrue(
                    "Expected diagnostics-io-test thread, got $cacheSizeThread",
                    cacheSizeThread?.startsWith("diagnostics-io-test") == true,
                )
                assertNotEquals(callerThread, cacheSizeThread)
                assertEquals(2_048L, snapshot.indexCacheSize)
            } finally {
                ioDispatcher.close()
            }
        }

    @Test
    fun nullCacheReturnsZeroRepoModulesWithoutNetworkFallback() =
        runTest {
            val fixture = Fixture()
            fixture.modules.cached = null
            fixture.modules.cacheSize = { 0L }
            fixture.installed.modules = { listOf(uiInstalled("mod.1", xposed = true)) }
            fixture.downloadsSize = { 256L }

            val snapshot = fixture.load(ioDispatcher = StandardTestDispatcher(testScheduler))

            assertEquals(1, fixture.modules.cacheReads)
            assertEquals(0, fixture.modules.indexCalls)
            assertEquals(0, snapshot.repoModules)
            assertEquals(1, snapshot.installedModules)
            assertEquals(256L, snapshot.downloadsSize)
        }

    @Test
    fun singleBranchFailureFallsBackWithoutCancellingSiblings() =
        runTest {
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val cases = listOf("installed", "repo", "downloads", "cacheSize")

            for (failingBranch in cases) {
                val fixture = Fixture()
                fixture.modules.cached = listOf(uiModule("a"), uiModule("b"))
                fixture.modules.cacheSize = {
                    if (failingBranch == "cacheSize") throw IOException("stat failed")
                    300L
                }
                fixture.modules.readCached = {
                    if (failingBranch == "repo") throw IOException("cache corrupt")
                    fixture.modules.cached
                }
                fixture.installed.modules = {
                    if (failingBranch == "installed") throw IOException("scan failed")
                    listOf(uiInstalled("mod.1", xposed = true))
                }
                fixture.downloadsSize = {
                    if (failingBranch == "downloads") throw IOException("storage unavailable")
                    700L
                }

                val snapshot = fixture.load(ioDispatcher = ioDispatcher)

                assertEquals(
                    "installed for $failingBranch",
                    if (failingBranch == "installed") 0 else 1,
                    snapshot.installedModules,
                )
                assertEquals(
                    "repo for $failingBranch",
                    if (failingBranch == "repo") 0 else 2,
                    snapshot.repoModules,
                )
                assertEquals(
                    "cacheSize for $failingBranch",
                    if (failingBranch == "cacheSize") 0L else 300L,
                    snapshot.indexCacheSize,
                )
                assertEquals(
                    "downloads for $failingBranch",
                    if (failingBranch == "downloads") 0L else 700L,
                    snapshot.downloadsSize,
                )
                assertEquals(ThemeMode.DARK.name, snapshot.theme)
                assertEquals(InstallMode.ROOT.name, snapshot.installMode)
                assertEquals(TranslationProvider.DEEPL.name, snapshot.translationProvider)
            }
        }

    @Test
    fun cancellationPropagatesOutOfLoadDiagnosticsSnapshot() =
        runTest {
            val gate = CompletableDeferred<Long>()
            val fixture = Fixture()
            fixture.downloadsSize = { gate.await() }

            val job = launch { fixture.load(ioDispatcher = StandardTestDispatcher(testScheduler)) }
            runCurrent()
            assertFalse(job.isCompleted)

            job.cancel()
            advanceUntilIdle()
            assertTrue(job.isCancelled)
        }

    private class Fixture {
        var themeFlow: Flow<ThemeMode> = flowOf(ThemeMode.DARK)
        var installModeFlow: Flow<InstallMode> = flowOf(InstallMode.ROOT)
        var translationFlow: Flow<TranslationSettings> =
            flowOf(TranslationSettings(provider = TranslationProvider.DEEPL))
        val installed = FakeInstalled()
        val modules = FakeModules()
        var downloadsSize: suspend () -> Long = { 0L }

        private val settings: SettingsRepository =
            strictProxy(SettingsRepository::class.java) { name, _ ->
                when (name) {
                    "getThemeMode" -> themeFlow
                    "getInstallMode" -> installModeFlow
                    "getTranslationSettings" -> translationFlow
                    else -> error("Unexpected SettingsRepository.$name")
                }
            }

        suspend fun load(ioDispatcher: CoroutineDispatcher): DiagnosticsSnapshot =
            loadDiagnosticsSnapshot(
                settings = settings,
                installedRepository = installed,
                moduleRepository = modules,
                downloadedBytes = { downloadsSize() },
                initial =
                    DiagnosticsSnapshot(
                        appVersion = "1.0.0 (1)",
                        androidVersion = "Android 15 (SDK 35)",
                        device = "Test Device",
                    ),
                ioDispatcher = ioDispatcher,
            )
    }

    private class FakeModules : ModuleRepository {
        var cached: List<Module>? = emptyList()
        var cacheReads = 0
        var indexCalls = 0
        var readCached: (suspend () -> List<Module>?)? = null
        var cacheSize: () -> Long = { 0L }

        override suspend fun getCachedIndex(): List<Module>? {
            cacheReads++
            return readCached?.invoke() ?: cached
        }

        override suspend fun getIndex(force: Boolean): List<Module> {
            indexCalls++
            error("Unexpected getIndex($force)")
        }

        override suspend fun refreshIndexIfNeeded(
            force: Boolean,
            onPartial: (suspend (List<Module>) -> Unit)?,
        ): List<Module> = error("Unexpected refreshIndexIfNeeded")

        override fun hasFetchedIndexThisSession(): Boolean = false

        override suspend fun getDetail(packageName: String): ModuleDetail = error("Unexpected getDetail")

        override suspend fun clearCache() = Unit

        override fun cacheSizeBytes(): Long = cacheSize()
    }

    private class FakeInstalled : InstalledModulesRepository {
        var modules: suspend () -> List<InstalledModule> = { emptyList() }

        override suspend fun getCachedInstalledModules(): List<InstalledModule>? = error("Unexpected getCachedInstalledModules")

        override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> = modules()

        override suspend fun getInstalledModule(packageName: String): InstalledModule? = error("Unexpected getInstalledModule")
    }
}

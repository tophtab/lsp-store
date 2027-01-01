package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.CatalogBrowseController
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogBrowseControllerTest {
    @Test
    fun rapidSearchDropsStaleResultsAndIgnoresDuplicateQueries() =
        runTest {
            val fixture = Fixture(this)
            val alpha = uiModule("dev.alpha", title = "Alpha", summary = "tools", stars = 100, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", summary = "tools", stars = 200, latestTime = "2026-02-01T00:00:00Z")
            fixture.loadCatalog(listOf(alpha, beta))

            fixture.controller.onSearchQueryChange("tools")
            assertEquals("tools", fixture.searchQuery)
            assertEquals(1, fixture.searchTick)
            // Duplicate query is a no-op and does not bump searchTick.
            fixture.controller.onSearchQueryChange("tools")
            assertEquals(1, fixture.searchTick)

            // Superseded query before background execution finishes.
            fixture.controller.onSearchQueryChange("alpha")
            assertEquals("alpha", fixture.searchQuery)
            assertEquals(2, fixture.searchTick)
            assertTrue(fixture.searchResults.isEmpty())

            fixture.drain()
            assertEquals(listOf(alpha), fixture.searchResults)
            assertEquals(listOf(alpha), fixture.searchMostStarred)
            assertTrue(fixture.publishedQueries.none { it == "tools" })
        }

    @Test
    fun emptyAndBlankQueryClearsResultsImmediatelyWithoutBumpingTick() =
        runTest {
            val fixture = Fixture(this)
            val alpha = uiModule("dev.alpha", title = "Alpha", stars = 50, latestTime = "2026-01-01T00:00:00Z")
            fixture.loadCatalog(listOf(alpha))

            fixture.controller.onSearchQueryChange("alpha")
            fixture.drain()
            assertEquals(listOf(alpha), fixture.searchResults)
            assertEquals(1, fixture.searchTick)

            // Blank query clears immediately without bumping searchTick or queueing background work.
            val pendingBeforeBlank = fixture.dispatcher.pendingCount
            fixture.controller.onSearchQueryChange("   ")
            runCurrent()
            assertEquals("   ", fixture.searchQuery)
            assertEquals(1, fixture.searchTick)
            assertTrue(fixture.searchResults.isEmpty())
            assertTrue(fixture.searchMostStarred.isEmpty())
            assertEquals(pendingBeforeBlank, fixture.dispatcher.pendingCount)

            // Restore a non-blank search, then verify clearSearch() clears immediately.
            fixture.controller.onSearchQueryChange("alpha")
            fixture.drain()
            assertEquals(listOf(alpha), fixture.searchResults)
            assertEquals(2, fixture.searchTick)

            fixture.controller.clearSearch()
            runCurrent()
            assertEquals("", fixture.searchQuery)
            assertEquals(2, fixture.searchTick)
            assertTrue(fixture.searchResults.isEmpty())
            assertTrue(fixture.searchMostStarred.isEmpty())
        }

    @Test
    fun searchScrollGateConsumesEachSearchTickOnce() =
        runTest {
            val fixture = Fixture(this)
            assertFalse(fixture.controller.consumeSearchScroll(fixture.searchTick))

            fixture.controller.onSearchQueryChange("first")
            assertEquals(1, fixture.searchTick)
            assertTrue(fixture.controller.consumeSearchScroll(fixture.searchTick))
            assertFalse(fixture.controller.consumeSearchScroll(fixture.searchTick))

            fixture.controller.onSearchQueryChange("second")
            assertEquals(2, fixture.searchTick)
            assertTrue(fixture.controller.consumeSearchScroll(fixture.searchTick))
            assertFalse(fixture.controller.consumeSearchScroll(fixture.searchTick))

            // Clearing does not bump tick, so scroll reset is not requested again.
            fixture.controller.clearSearch()
            assertEquals(2, fixture.searchTick)
            assertFalse(fixture.controller.consumeSearchScroll(fixture.searchTick))
        }

    @Test
    fun concurrentUpdateCatalogDropsSupersededBatch() =
        runTest {
            val fixture = Fixture(this)
            val staleModules = listOf(uiModule("dev.stale", title = "Stale", stars = 10))
            val freshModules = listOf(uiModule("dev.fresh", title = "Fresh", stars = 99))
            val staleInstalled = listOf(uiInstalled("dev.stale"))
            val freshInstalled = listOf(uiInstalled("dev.fresh"))

            val staleJob = launch { fixture.controller.updateCatalog(staleModules, cachedInstalled = staleInstalled) }
            runCurrent()
            val freshJob = launch { fixture.controller.updateCatalog(freshModules, cachedInstalled = freshInstalled) }
            runCurrent()

            fixture.drain()
            staleJob.join()
            freshJob.join()

            assertSame(freshModules, fixture.controller.index)
            assertEquals(mapOf("dev.fresh" to freshModules.single()), fixture.controller.byPackage)
            assertEquals(freshInstalled, fixture.controller.installed)
            assertEquals(freshModules, fixture.controller.shelves.value.recentlyUpdated)
            assertEquals(setOf("dev.fresh"), fixture.controller.installedPackages)
            assertEquals(listOf(freshModules), fixture.shelvesHistory.map { it.recentlyUpdated })
        }

    @Test
    fun concurrentRebuildShelvesDropsStaleHiddenSnapshot() =
        runTest {
            val fixture = Fixture(this)
            val alpha = uiModule("dev.alpha", title = "Alpha", stars = 10, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", stars = 20, latestTime = "2026-02-01T00:00:00Z")
            fixture.loadCatalog(listOf(alpha, beta))
            fixture.shelvesHistory.clear()

            // First rebuild starts with empty hidden rules, then hidden rules change before it completes.
            val staleJob = launch { fixture.controller.rebuildShelves() }
            runCurrent()
            fixture.controller.updateHidden(HiddenModules(packages = setOf("dev.alpha")))
            val freshJob = launch { fixture.controller.rebuildShelves() }
            runCurrent()

            fixture.drain()
            staleJob.join()
            freshJob.join()

            assertEquals(listOf(beta), fixture.controller.shelves.value.recentlyUpdated)
            assertEquals(listOf(listOf(beta)), fixture.shelvesHistory.map { it.recentlyUpdated })
        }

    @Test
    fun installedBadgesDeriveFromDirectMatchesAndLinks() =
        runTest {
            val fixture = Fixture(this)
            val alpha = uiModule("dev.alpha", title = "Alpha")
            val beta = uiModule("dev.beta", title = "Beta")
            val gamma = uiModule("dev.gamma", title = "Gamma")
            fixture.loadCatalog(
                listOf(alpha, beta, gamma),
                cachedInstalled = listOf(uiInstalled("dev.alpha"), uiInstalled("com.alias.beta")),
            )

            assertEquals(setOf("dev.alpha"), fixture.controller.installedPackages)
            assertEquals(setOf("dev.alpha"), fixture.installedPackages)

            fixture.controller.updateLinks(mapOf("com.alias.beta" to "dev.beta"))
            fixture.controller.rebuildInstalledBadges()
            assertEquals(setOf("dev.alpha", "dev.beta"), fixture.controller.installedPackages)
            assertEquals(setOf("dev.alpha", "dev.beta"), fixture.installedPackages)

            fixture.controller.updateInstalled(listOf(uiInstalled("dev.gamma")))
            fixture.controller.rebuildInstalledBadges()
            assertEquals(setOf("dev.gamma"), fixture.controller.installedPackages)
            assertEquals(setOf("dev.gamma"), fixture.installedPackages)
        }

    @Test
    fun liveInstallerUpdatesRespectGateReloadWithForceAndIgnoreScanFailures() =
        runTest {
            val fixture = Fixture(this)
            val alpha = uiModule("dev.alpha", title = "Alpha")
            val beta = uiModule("dev.beta", title = "Beta")
            fixture.loadCatalog(listOf(alpha, beta))

            // Gated off (e.g. ExploreViewModel before initialized == true): events are ignored.
            fixture.allowLiveUpdates = false
            fixture.installedRepository.scan = { listOf(uiInstalled("dev.alpha")) }
            fixture.installedPackageEvents.emit("dev.alpha")
            fixture.packageChangeEvents.emit("dev.alpha")
            runCurrent()
            assertTrue(fixture.installedRepository.scanForces.isEmpty())
            assertEquals(0, fixture.liveReloadCount)
            assertTrue(fixture.installedPackages.isEmpty())

            // Gate opens: installedPackageEvents triggers force scan and callback.
            fixture.allowLiveUpdates = true
            fixture.installedPackageEvents.emit("dev.alpha")
            runCurrent()
            assertEquals(listOf(true), fixture.installedRepository.scanForces)
            assertEquals(setOf("dev.alpha"), fixture.installedPackages)
            assertEquals(1, fixture.liveReloadCount)

            // packageChangeEvents also triggers force scan and callback.
            fixture.installedRepository.scan = { listOf(uiInstalled("dev.alpha"), uiInstalled("dev.beta")) }
            fixture.packageChangeEvents.emit("dev.beta")
            runCurrent()
            assertEquals(listOf(true, true), fixture.installedRepository.scanForces)
            assertEquals(setOf("dev.alpha", "dev.beta"), fixture.installedPackages)
            assertEquals(2, fixture.liveReloadCount)

            // Scan failure keeps existing badges intact and does not invoke onLiveInstalledReloaded.
            fixture.installedRepository.scan = { throw IOException("PackageManager unavailable") }
            fixture.packageChangeEvents.emit("dev.beta")
            runCurrent()
            assertEquals(listOf(true, true, true), fixture.installedRepository.scanForces)
            assertEquals(setOf("dev.alpha", "dev.beta"), fixture.installedPackages)
            assertEquals(2, fixture.liveReloadCount)
        }

    private class Fixture(
        private val scope: TestScope,
    ) {
        val dispatcher = QueuedDispatcher()
        val installedRepository = FakeInstalledRepository()
        val installedPackageEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val packageChangeEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)

        var searchQuery: String = ""
        var searchTick: Int = 0
        var searchResults: List<Module> = emptyList()
        var searchMostStarred: List<Module> = emptyList()
        var installedPackages: Set<String> = emptySet()
        var allowLiveUpdates: Boolean = true
        var liveReloadCount: Int = 0
        val publishedQueries = mutableListOf<String>()
        val shelvesHistory = mutableListOf<HomeShelves>()

        val controller =
            CatalogBrowseController(
                scope = scope.backgroundScope,
                installedRepository = installedRepository,
                installedPackageEvents = installedPackageEvents,
                packageChangeEvents = packageChangeEvents,
                dispatcher = dispatcher,
                readSearchQuery = { searchQuery },
                onSearchQueryChanged = { query, bumpTick, clearResults ->
                    searchQuery = query
                    if (bumpTick) searchTick++
                    if (clearResults) {
                        searchResults = emptyList()
                        searchMostStarred = emptyList()
                    }
                },
                onSearchResults = { query, shelves ->
                    publishedQueries += query
                    searchResults = shelves.recentlyUpdated
                    searchMostStarred = shelves.mostStarred
                },
                onInstalledPackagesChanged = { installedPackages = it },
                onShelvesChanged = { shelvesHistory += it },
                shouldHandleLiveUpdates = { allowLiveUpdates },
                onLiveInstalledReloaded = { liveReloadCount++ },
            )

        suspend fun loadCatalog(
            modules: List<Module>,
            cachedInstalled: List<InstalledModule>? = null,
        ) {
            val job = scope.launch { controller.updateCatalog(modules, cachedInstalled) }
            scope.runCurrent()
            drain()
            job.join()
        }

        fun drain() {
            repeat(4) {
                dispatcher.runAll()
                scope.runCurrent()
            }
        }
    }

    private class FakeInstalledRepository : InstalledModulesRepository {
        var scan: suspend (Boolean) -> List<InstalledModule> = { emptyList() }
        val scanForces = mutableListOf<Boolean>()

        override suspend fun getCachedInstalledModules(): List<InstalledModule>? = null

        override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> {
            scanForces += force
            return scan(force)
        }

        override suspend fun getInstalledModule(packageName: String): InstalledModule? = null
    }
}

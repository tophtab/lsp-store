package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.CatalogBrowseController
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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

    @Test
    fun lazyModeSkipsShelvesBuildWhenSearchQueryIsBlank() =
        runTest {
            val fixture = Fixture(this, eagerShelves = false)
            val alpha = uiModule("dev.alpha", title = "Alpha", stars = 100, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", stars = 200, latestTime = "2026-02-01T00:00:00Z")
            val countingCatalog = CountingList(listOf(alpha, beta))

            val loadJob =
                launch {
                    fixture.controller.updateCatalog(
                        countingCatalog,
                        cachedInstalled = listOf(uiInstalled("dev.alpha")),
                    )
                }
            runCurrent()
            // Only associateBy is queued on the background dispatcher; no HomeShelves.build().
            assertEquals(1, fixture.dispatcher.pendingCount)
            fixture.dispatcher.runAll()
            runCurrent()
            loadJob.join()

            assertEquals(0, fixture.dispatcher.pendingCount)
            assertEquals(countingCatalog.size, countingCatalog.reads)
            assertEquals(mapOf("dev.alpha" to alpha, "dev.beta" to beta), fixture.controller.byPackage)
            assertEquals(setOf("dev.alpha"), fixture.installedPackages)
            assertEquals(HomeShelves(), fixture.controller.shelves.value)

            // Updating hidden rules and calling rebuildShelves() while blank dispatches zero work.
            fixture.controller.updateHidden(HiddenModules(packages = setOf("dev.alpha")))
            val rebuildJob = launch { fixture.controller.rebuildShelves() }
            runCurrent()
            assertEquals(0, fixture.dispatcher.pendingCount)
            rebuildJob.join()

            assertEquals(countingCatalog.size, countingCatalog.reads)
            assertEquals(HomeShelves(), fixture.controller.shelves.value)
        }

    @Test
    fun lazyModeBuildsOnceOnFirstSearchAndReusesCacheAcrossKeystrokes() =
        runTest {
            val fixture = Fixture(this, eagerShelves = false)
            val old = uiModule("dev.alpha", title = "Alpha", summary = "tools", stars = 200, latestTime = "2026-01-01T00:00:00Z")
            val fresh = uiModule("dev.beta", title = "Beta", summary = "tools", stars = 50, latestTime = "2026-02-01T00:00:00Z")
            val hidden = uiModule("dev.hidden", title = "Hidden", summary = "tools", stars = 500, latestTime = "2026-03-01T00:00:00Z")
            val countingCatalog = CountingList(listOf(old, fresh, hidden))

            fixture.controller.updateHidden(HiddenModules(packages = setOf("dev.hidden")))
            fixture.loadCatalog(countingCatalog)
            val readsAfterLoad = countingCatalog.reads
            assertEquals(countingCatalog.size, readsAfterLoad)

            // First non-blank search triggers one lazy HomeShelves.build() on the background dispatcher.
            fixture.controller.onSearchQueryChange("tools")
            runCurrent()
            assertTrue(fixture.dispatcher.pendingCount > 0)
            fixture.drain()

            val readsAfterFirstSearch = countingCatalog.reads
            assertTrue("Expected one HomeShelves.build() pass", readsAfterFirstSearch > readsAfterLoad)
            assertEquals(listOf(fresh, old), fixture.searchResults)
            assertEquals(listOf(old, fresh), fixture.searchMostStarred)

            // Subsequent keystrokes reuse cached HomeShelves without re-reading the raw catalog list.
            fixture.controller.onSearchQueryChange("alpha")
            fixture.drain()
            assertEquals(listOf(old), fixture.searchResults)
            assertEquals(listOf(old), fixture.searchMostStarred)
            assertEquals(readsAfterFirstSearch, countingCatalog.reads)

            fixture.controller.onSearchQueryChange("beta")
            fixture.drain()
            assertEquals(listOf(fresh), fixture.searchResults)
            assertEquals(listOf(fresh), fixture.searchMostStarred)
            assertEquals(readsAfterFirstSearch, countingCatalog.reads)
        }

    @Test
    fun lazyModeDeduplicatesInFlightBuildDuringRapidTyping() =
        runTest {
            val fixture = Fixture(this, eagerShelves = false)
            val alpha = uiModule("dev.alpha", title = "Alpha", summary = "tools", stars = 100, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", summary = "tools", stars = 200, latestTime = "2026-02-01T00:00:00Z")
            val countingCatalog = CountingList(listOf(alpha, beta))

            fixture.loadCatalog(countingCatalog)
            val readsAfterLoad = countingCatalog.reads

            // Type multiple keystrokes before the background dispatcher runs.
            fixture.controller.onSearchQueryChange("t")
            runCurrent()
            fixture.controller.onSearchQueryChange("to")
            runCurrent()
            fixture.controller.onSearchQueryChange("alpha")
            runCurrent()

            assertEquals(1, fixture.dispatcher.pendingCount)
            fixture.drain()

            // Exactly one HomeShelves.build() scan ran and only the latest query was published.
            assertEquals(readsAfterLoad + countingCatalog.size, countingCatalog.reads)
            assertEquals(listOf(alpha), fixture.searchResults)
            assertEquals(listOf(alpha), fixture.searchMostStarred)
            assertTrue(fixture.publishedQueries.none { it == "t" || it == "to" })
        }

    @Test
    fun lazyModeRebuildsDuringActiveSearchAndGuardsAgainstStaleCompletions() =
        runTest {
            val fixture = Fixture(this, eagerShelves = false)
            val alpha = uiModule("dev.alpha", title = "Alpha", summary = "tools", stars = 100, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", summary = "tools", stars = 200, latestTime = "2026-02-01T00:00:00Z")
            val gamma = uiModule("dev.gamma", title = "Gamma", summary = "tools", stars = 300, latestTime = "2026-03-01T00:00:00Z")
            fixture.loadCatalog(listOf(alpha, beta))

            fixture.controller.onSearchQueryChange("tools")
            fixture.drain()
            assertEquals(listOf(beta, alpha), fixture.searchResults)

            // Concurrent stale rebuildShelves() before hidden rules change must be dropped.
            val staleRebuild = launch { fixture.controller.rebuildShelves() }
            runCurrent()
            fixture.controller.updateHidden(HiddenModules(packages = setOf("dev.alpha")))
            val freshRebuild = launch { fixture.controller.rebuildShelves() }
            runCurrent()

            fixture.drain()
            staleRebuild.join()
            freshRebuild.join()

            assertEquals(listOf(beta), fixture.searchResults)
            assertEquals(listOf(beta), fixture.searchMostStarred)

            // Updating catalog during an active search rebuilds shelves and refreshes results.
            fixture.loadCatalog(listOf(alpha, beta, gamma))
            assertEquals(listOf(gamma, beta), fixture.searchResults)
            assertEquals(listOf(gamma, beta), fixture.searchMostStarred)
        }

    @Test
    fun lazyModeInvalidatesCachedShelvesWhileBlankWithoutLeakingStaleResults() =
        runTest {
            val fixture = Fixture(this, eagerShelves = false)
            val alpha = uiModule("dev.alpha", title = "Alpha", summary = "tools", stars = 100, latestTime = "2026-01-01T00:00:00Z")
            val beta = uiModule("dev.beta", title = "Beta", summary = "tools", stars = 200, latestTime = "2026-02-01T00:00:00Z")
            val countingCatalog = CountingList(listOf(alpha, beta))
            fixture.loadCatalog(countingCatalog)

            // Build cache via initial search, then clear search.
            fixture.controller.onSearchQueryChange("alpha")
            fixture.drain()
            assertEquals(listOf(alpha), fixture.searchResults)
            assertEquals(1, fixture.searchTick)

            val pendingBeforeBlank = fixture.dispatcher.pendingCount
            fixture.controller.onSearchQueryChange("   ")
            runCurrent()
            assertEquals(1, fixture.searchTick)
            assertTrue(fixture.searchResults.isEmpty())
            assertEquals(pendingBeforeBlank, fixture.dispatcher.pendingCount)

            fixture.controller.clearSearch()
            runCurrent()
            assertEquals(1, fixture.searchTick)

            // Hide alpha while search is blank: zero background work, cache invalidated.
            val readsBeforeHide = countingCatalog.reads
            fixture.controller.updateHidden(HiddenModules(packages = setOf("dev.alpha")))
            val rebuildJob = launch { fixture.controller.rebuildShelves() }
            runCurrent()
            assertEquals(0, fixture.dispatcher.pendingCount)
            rebuildJob.join()
            assertEquals(readsBeforeHide, countingCatalog.reads)

            // Searching "alpha" again must not leak stale pre-hide results before rebuild finishes.
            fixture.publishedQueries.clear()
            fixture.controller.onSearchQueryChange("alpha")
            runCurrent()
            assertTrue(fixture.searchResults.isEmpty())
            fixture.drain()
            assertTrue(fixture.searchResults.isEmpty())
            assertTrue(fixture.searchMostStarred.isEmpty())
            assertEquals(listOf("alpha"), fixture.publishedQueries)
        }

    @Test
    fun synthetic5000ModuleExploreBlankPathAvoidsHomeShelvesBuildInLazyMode() =
        runTest {
            val rawCatalog =
                List(5_000) { i ->
                    uiModule(
                        packageName = "dev.example.mod$i",
                        title = "Module $i",
                        summary = if (i % 10 == 0) "networking tools helper" else "utility extension",
                        stars = (i * 37) % 10_000,
                        latestTime = "2026-01-${(i % 28 + 1).toString().padStart(2, '0')}T00:00:00Z",
                    )
                }
            val hiddenUpdate = HiddenModules(packages = setOf("dev.example.mod0"), keywords = listOf("utility"))

            // Baseline (eager): updateCatalog + hidden-rule rebuildShelves executes two full HomeShelves.build() passes.
            val eagerCatalog = CountingList(rawCatalog)
            val eagerFixture = Fixture(this, eagerShelves = true)
            val eagerStartNs = System.nanoTime()
            eagerFixture.loadCatalog(eagerCatalog)
            eagerFixture.controller.updateHidden(hiddenUpdate)
            val eagerRebuild = launch { eagerFixture.controller.rebuildShelves() }
            runCurrent()
            eagerFixture.drain()
            eagerRebuild.join()
            val eagerNs = System.nanoTime() - eagerStartNs
            val eagerBuildReads = eagerCatalog.reads - rawCatalog.size
            assertTrue("Expected eager mode to scan catalog for HomeShelves.build()", eagerBuildReads >= rawCatalog.size * 2)

            // Post-fix (lazy): updateCatalog + hidden-rule rebuildShelves while blank does zero HomeShelves.build() passes.
            val lazyCatalog = CountingList(rawCatalog)
            val lazyFixture = Fixture(this, eagerShelves = false)
            val lazyStartNs = System.nanoTime()
            lazyFixture.loadCatalog(lazyCatalog)
            lazyFixture.controller.updateHidden(hiddenUpdate)
            val lazyRebuild = launch { lazyFixture.controller.rebuildShelves() }
            runCurrent()
            assertEquals(0, lazyFixture.dispatcher.pendingCount)
            lazyRebuild.join()
            val lazyNs = System.nanoTime() - lazyStartNs
            val lazyBuildReads = lazyCatalog.reads - rawCatalog.size
            assertEquals(0, lazyBuildReads)

            println(
                "ExploreBlankPathBenchmark (5000 modules): eager=${eagerNs / 1_000}us " +
                    "(buildReads=$eagerBuildReads), lazy=${lazyNs / 1_000}us (buildReads=$lazyBuildReads)",
            )
        }

    @Test
    fun hostAppSearchResolvesInstalledScopeLabelsLazilyAndRecomputesWhenScopeIndexUpdates() =
        runTest {
            val scopeIndex = MutableStateFlow<Map<String, List<String>>>(emptyMap())
            val resolvedRequests = mutableListOf<Set<String>>()
            val fixture =
                Fixture(
                    this,
                    scopeIndex = scopeIndex,
                    resolveScopeLabels = { pkgs ->
                        resolvedRequests += pkgs
                        pkgs.associateWith { pkg -> if (pkg == "com.custom.host") "本地宿主" else pkg }
                    },
                )
            val customMod =
                uiModule(
                    "dev.custom.mod",
                    title = "OpaqueMod",
                    stars = 50,
                    latestTime = "2026-02-01T00:00:00Z",
                    scope = listOf("com.custom.host", "com.uninstalled.host"),
                )
            val lateScopedMod =
                uiModule(
                    "dev.late.mod",
                    title = "LateMod",
                    stars = 80,
                    latestTime = "2026-02-02T00:00:00Z",
                )
            fixture.loadCatalog(
                listOf(customMod, lateScopedMod),
                cachedInstalled = listOf(uiInstalled("com.custom.host", label = "本地宿主", xposed = false)),
            )

            // Blank search never triggers lazy installed scope label resolution.
            assertTrue(resolvedRequests.isEmpty())

            // Searching by the installed host app's custom label lazily resolves only installed scope packages.
            fixture.controller.onSearchQueryChange("本地宿主")
            fixture.drain()
            assertEquals(listOf(setOf("com.custom.host")), resolvedRequests)
            assertEquals(listOf(customMod), fixture.searchResults)

            // Searching by Chinese alias updates automatically when background scopeIndex arrives.
            fixture.controller.onSearchQueryChange("微信")
            fixture.drain()
            assertTrue(fixture.searchResults.isEmpty())

            scopeIndex.value = mapOf("dev.late.mod" to listOf("com.tencent.mm"))
            fixture.drain()
            assertEquals(listOf(lateScopedMod), fixture.searchResults)
        }

    private class Fixture(
        private val scope: TestScope,
        eagerShelves: Boolean = true,
        scopeIndex: MutableStateFlow<Map<String, List<String>>> = MutableStateFlow(emptyMap()),
        resolveScopeLabels: suspend (Set<String>) -> Map<String, String> = { emptyMap() },
    ) {
        val dispatcher = QueuedDispatcher()
        val installedRepository = FakeInstalledModulesRepository()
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
                onShelvesChanged = if (eagerShelves) ({ shelvesHistory += it }) else null,
                shouldHandleLiveUpdates = { allowLiveUpdates },
                onLiveInstalledReloaded = { liveReloadCount++ },
                scopeIndex = scopeIndex,
                resolveScopeLabels = resolveScopeLabels,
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
}

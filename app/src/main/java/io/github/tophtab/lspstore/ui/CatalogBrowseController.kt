package io.github.tophtab.lspstore.ui

import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.screens.home.CatalogSearchResult
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import io.github.tophtab.lspstore.ui.screens.home.catalogSearchResults
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared catalog browsing orchestration composed by Home and Explore view models:
 * asynchronous search filtering with stale-query dropping, search scroll-reset gating,
 * background index/shelf rebuilding with staleness guards, and live installed-badge updates.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CatalogBrowseController(
    private val scope: CoroutineScope,
    private val installedRepository: InstalledModulesRepository,
    installedPackageEvents: Flow<String>,
    packageChangeEvents: Flow<String>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val readSearchQuery: () -> String,
    private val onSearchQueryChanged: (query: String, bumpTick: Boolean, clearResults: Boolean) -> Unit,
    private val onSearchResults: (query: String, shelves: HomeShelves) -> Unit,
    private val onInstalledPackagesChanged: (Set<String>) -> Unit,
    private val onShelvesChanged: ((HomeShelves) -> Unit)? = null,
    private val buildShelvesEagerly: Boolean = onShelvesChanged != null,
    private val shouldHandleLiveUpdates: () -> Boolean = { true },
    private val onLiveInstalledReloaded: () -> Unit = {},
) {
    constructor(
        scope: CoroutineScope,
        installedRepository: InstalledModulesRepository,
        installer: ApkInstaller,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        readSearchQuery: () -> String,
        onSearchQueryChanged: (query: String, bumpTick: Boolean, clearResults: Boolean) -> Unit,
        onSearchResults: (query: String, shelves: HomeShelves) -> Unit,
        onInstalledPackagesChanged: (Set<String>) -> Unit,
        onShelvesChanged: ((HomeShelves) -> Unit)? = null,
        buildShelvesEagerly: Boolean = onShelvesChanged != null,
        shouldHandleLiveUpdates: () -> Boolean = { true },
        onLiveInstalledReloaded: () -> Unit = {},
    ) : this(
        scope = scope,
        installedRepository = installedRepository,
        installedPackageEvents = installer.installedPackages,
        packageChangeEvents = installer.packageChanges,
        dispatcher = dispatcher,
        readSearchQuery = readSearchQuery,
        onSearchQueryChanged = onSearchQueryChanged,
        onSearchResults = onSearchResults,
        onInstalledPackagesChanged = onInstalledPackagesChanged,
        onShelvesChanged = onShelvesChanged,
        buildShelvesEagerly = buildShelvesEagerly,
        shouldHandleLiveUpdates = shouldHandleLiveUpdates,
        onLiveInstalledReloaded = onLiveInstalledReloaded,
    )

    var index: List<Module> = emptyList()
        private set
    var byPackage: Map<String, Module> = emptyMap()
        private set
    private val _shelves = MutableStateFlow(HomeShelves())
    val shelves: StateFlow<HomeShelves> = _shelves.asStateFlow()
    private val activeShelves = MutableStateFlow<HomeShelves?>(if (buildShelvesEagerly) _shelves.value else null)
    private var shelvesBuiltForIndex: List<Module>? = null
    private var shelvesBuiltForHidden: HiddenModules? = null
    private var lazyBuildJob: Job? = null
    private var lazyBuildIndex: List<Module>? = null
    private var lazyBuildHidden: HiddenModules? = null
    var installed: List<InstalledModule> = emptyList()
        private set
    var links: Map<String, String> = emptyMap()
        private set
    var hidden: HiddenModules = HiddenModules()
        private set
    var installedPackages: Set<String> = emptySet()
        private set

    private val searchQuery = MutableStateFlow("")
    private val searchScrollGate = RefreshScrollGate()

    init {
        scope.launch {
            if (buildShelvesEagerly) {
                catalogSearchResults(_shelves, searchQuery, dispatcher).collect { result ->
                    if (readSearchQuery() != result.query) return@collect
                    onSearchResults(result.query, result.shelves)
                }
            } else {
                combine(activeShelves, searchQuery) { currentShelves, currentQuery ->
                    currentShelves to currentQuery
                }.mapLatest { (currentShelves, currentQuery) ->
                    when {
                        currentQuery.isBlank() -> {
                            CatalogSearchResult(currentQuery)
                        }

                        currentShelves == null -> {
                            null
                        }

                        else -> {
                            val matched = withContext(dispatcher) { currentShelves.search(currentQuery) }
                            CatalogSearchResult(currentQuery, matched)
                        }
                    }
                }.collect { result ->
                    if (result == null) return@collect
                    if (readSearchQuery() != result.query) return@collect
                    onSearchResults(result.query, result.shelves)
                }
            }
        }
        scope.launch {
            // Keep installed badges live after installing or removing a module
            // from the detail page or another app without requiring pull-to-refresh.
            installedPackageEvents.collect { reloadInstalled() }
        }
        scope.launch {
            packageChangeEvents.collect { reloadInstalled() }
        }
    }

    fun consumeSearchScroll(currentTick: Int): Boolean = searchScrollGate.consume(currentTick)

    fun onSearchQueryChange(query: String) {
        if (query == readSearchQuery()) return
        searchQuery.value = query
        onSearchQueryChanged(query, query.isNotBlank(), query.isBlank())
        if (!buildShelvesEagerly) {
            if (query.isBlank()) {
                cancelLazyShelfBuild()
            } else if (!hasFreshShelves()) {
                scheduleLazyShelfBuild()
            }
        }
    }

    fun clearSearch() {
        onSearchQueryChange("")
    }

    suspend fun updateCatalog(
        modules: List<Module>,
        cachedInstalled: List<InstalledModule>? = null,
    ) {
        index = modules
        if (!buildShelvesEagerly && !hasFreshShelves()) {
            invalidateLazyShelves()
        }
        val mapped = withContext(dispatcher) { modules.associateBy { it.packageName } }
        if (index !== modules) return
        byPackage = mapped
        cachedInstalled?.let { installed = it }
        rebuildShelves()
        rebuildInstalledBadges()
    }

    fun updateHidden(value: HiddenModules) {
        hidden = value
        if (!buildShelvesEagerly && !hasFreshShelves()) {
            invalidateLazyShelves()
        }
    }

    fun updateLinks(value: Map<String, String>) {
        links = value
    }

    fun updateInstalled(modules: List<InstalledModule>) {
        installed = modules
    }

    suspend fun rebuildShelves() {
        if (!buildShelvesEagerly && !hasActiveSearch()) {
            if (!hasFreshShelves()) {
                invalidateLazyShelves()
            }
            return
        }
        cancelLazyShelfBuild()
        val currentIndex = index
        val currentHidden = hidden
        val built = withContext(dispatcher) { HomeShelves.build(currentIndex, currentHidden) }
        if (index !== currentIndex || hidden != currentHidden) return
        publishBuiltShelves(currentIndex, currentHidden, built)
    }

    fun rebuildInstalledBadges() {
        installedPackages = repoPackagesOf(installed, byPackage, links)
        onInstalledPackagesChanged(installedPackages)
    }

    private fun hasActiveSearch(): Boolean = readSearchQuery().isNotBlank()

    private fun hasFreshShelves(
        currentIndex: List<Module> = index,
        currentHidden: HiddenModules = hidden,
    ): Boolean = shelvesBuiltForIndex === currentIndex && shelvesBuiltForHidden == currentHidden

    private fun invalidateLazyShelves() {
        cancelLazyShelfBuild()
        shelvesBuiltForIndex = null
        shelvesBuiltForHidden = null
        activeShelves.value = null
    }

    private fun cancelLazyShelfBuild() {
        lazyBuildJob?.cancel()
        lazyBuildJob = null
        lazyBuildIndex = null
        lazyBuildHidden = null
    }

    private fun scheduleLazyShelfBuild() {
        val currentIndex = index
        val currentHidden = hidden
        if (lazyBuildJob?.isActive == true && lazyBuildIndex === currentIndex && lazyBuildHidden == currentHidden) {
            return
        }
        cancelLazyShelfBuild()
        lazyBuildIndex = currentIndex
        lazyBuildHidden = currentHidden
        lazyBuildJob =
            scope.launch {
                try {
                    val built = withContext(dispatcher) { HomeShelves.build(currentIndex, currentHidden) }
                    if (index !== currentIndex || hidden != currentHidden) return@launch
                    publishBuiltShelves(currentIndex, currentHidden, built)
                } finally {
                    if (lazyBuildIndex === currentIndex && lazyBuildHidden == currentHidden) {
                        lazyBuildIndex = null
                        lazyBuildHidden = null
                    }
                }
            }
    }

    private fun publishBuiltShelves(
        builtIndex: List<Module>,
        builtHidden: HiddenModules,
        built: HomeShelves,
    ) {
        shelvesBuiltForIndex = builtIndex
        shelvesBuiltForHidden = builtHidden
        _shelves.value = built
        activeShelves.value = built
        onShelvesChanged?.invoke(built)
    }

    private suspend fun reloadInstalled() {
        if (!shouldHandleLiveUpdates()) return
        val scanned =
            runCatchingCancellable {
                installedRepository.getInstalledModules(force = true)
            }.getOrNull() ?: return
        if (!shouldHandleLiveUpdates()) return
        installed = scanned
        rebuildInstalledBadges()
        onLiveInstalledReloaded()
    }
}

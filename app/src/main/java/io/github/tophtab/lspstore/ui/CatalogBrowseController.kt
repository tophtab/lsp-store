package io.github.tophtab.lspstore.ui

import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import io.github.tophtab.lspstore.ui.screens.home.catalogSearchResults
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared catalog browsing orchestration composed by Home and Explore view models:
 * asynchronous search filtering with stale-query dropping, search scroll-reset gating,
 * background index/shelf rebuilding with staleness guards, and live installed-badge updates.
 */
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
    private val onShelvesChanged: (HomeShelves) -> Unit = {},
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
        onShelvesChanged: (HomeShelves) -> Unit = {},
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
        shouldHandleLiveUpdates = shouldHandleLiveUpdates,
        onLiveInstalledReloaded = onLiveInstalledReloaded,
    )

    var index: List<Module> = emptyList()
        private set
    var byPackage: Map<String, Module> = emptyMap()
        private set
    private val _shelves = MutableStateFlow(HomeShelves())
    val shelves: StateFlow<HomeShelves> = _shelves.asStateFlow()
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
            catalogSearchResults(_shelves, searchQuery, dispatcher).collect { result ->
                if (readSearchQuery() != result.query) return@collect
                onSearchResults(result.query, result.shelves)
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
    }

    fun clearSearch() {
        onSearchQueryChange("")
    }

    suspend fun updateCatalog(
        modules: List<Module>,
        cachedInstalled: List<InstalledModule>? = null,
    ) {
        index = modules
        val mapped = withContext(dispatcher) { modules.associateBy { it.packageName } }
        if (index !== modules) return
        byPackage = mapped
        cachedInstalled?.let { installed = it }
        rebuildShelves()
        rebuildInstalledBadges()
    }

    fun updateHidden(value: HiddenModules) {
        hidden = value
    }

    fun updateLinks(value: Map<String, String>) {
        links = value
    }

    fun updateInstalled(modules: List<InstalledModule>) {
        installed = modules
    }

    suspend fun rebuildShelves() {
        val currentIndex = index
        val currentHidden = hidden
        val built = withContext(dispatcher) { HomeShelves.build(currentIndex, currentHidden) }
        if (index !== currentIndex || hidden != currentHidden) return
        _shelves.value = built
        onShelvesChanged(built)
    }

    fun rebuildInstalledBadges() {
        installedPackages = repoPackagesOf(installed, byPackage, links)
        onInstalledPackagesChanged(installedPackages)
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

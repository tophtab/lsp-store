package io.github.tophtab.lspstore.ui.screens.explore

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.repository.ExploreRepository
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreDeck
import io.github.tophtab.lspstore.domain.model.ExploreSnapshot
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.CatalogLoader
import io.github.tophtab.lspstore.ui.RefreshScrollGate
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExploreUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val recentlyUpdated: List<Module> = emptyList(),
    val mostStarred: List<Module> = emptyList(),
    val installedPackages: Set<String> = emptySet(),
    val favouritePackages: Set<String> = emptySet(),
    /** Modules opened during this Explore session stay in place until refresh or exit. */
    val sessionSeenPackages: Set<String> = emptySet(),
    val searchQuery: String = "",
    val searchResults: List<Module> = emptyList(),
    val searchTick: Int = 0,
    val selectedTabIndex: Int = 0,
    val cooldownDays: Int = ExploreCooldown.DEFAULT_DAYS,
    val recentScrollIndex: Int = 0,
    val recentScrollTick: Int = 0,
    val starredScrollIndex: Int = 0,
    val starredScrollTick: Int = 0,
    val message: String? = null,
)

class ExploreViewModel internal constructor(
    private val moduleRepository: ModuleRepository,
    private val installedRepository: InstalledModulesRepository,
    private val libraryRepository: LibraryRepository,
    private val settingsRepository: SettingsRepository,
    private val exploreRepository: ExploreRepository,
    private val packageChanges: Flow<Any>,
    private val loadFailedMessage: (Throwable) -> String,
    private val resetDoneMessage: () -> String,
) : ViewModel() {

    constructor(container: AppContainer) : this(
        moduleRepository = container.moduleRepository,
        installedRepository = container.installedRepository,
        libraryRepository = container.libraryRepository,
        settingsRepository = container.settingsRepository,
        exploreRepository = container.exploreRepository,
        packageChanges = container.installer.packageChanges,
        loadFailedMessage = { it.toUserMessage(container.appContext, R.string.home_load_failed) },
        resetDoneMessage = { container.appContext.getString(R.string.explore_reset_done) },
    )

    private val catalogLoader = CatalogLoader(moduleRepository, installedRepository)

    private val _state = MutableStateFlow(ExploreUiState())
    val state = _state.asStateFlow()

    private var index: List<Module> = emptyList()
    private var byPackage: Map<String, Module> = emptyMap()
    private var fullShelves = HomeShelves()
    private var installedRaw: List<InstalledModule> = emptyList()
    private var installedPackages: Set<String> = emptySet()
    private var links: Map<String, String> = emptyMap()
    private var hidden: HiddenModules = HiddenModules()
    private var favourites: Set<String> = emptySet()
    private var seenAt: Map<String, Long> = emptyMap()
    private var snapshot: ExploreSnapshot = ExploreSnapshot()
    private var cooldownDays: Int = ExploreCooldown.DEFAULT_DAYS
    private var initialized: Boolean = false
    private var loadJob: Job? = null

    private val recentScrollGate = RefreshScrollGate()
    private val starredScrollGate = RefreshScrollGate()
    private val searchScrollGate = RefreshScrollGate()

    /** Packages opened in this Explore session so returning from Detail never shifts the list. */
    private val sessionOpenedPackages = mutableSetOf<String>()
    private var sessionStartedAtMillis: Long = System.currentTimeMillis()
    private var lastSavedRecentAnchor: String? = null
    private var lastSavedStarredAnchor: String? = null

    init {
        loadInitial()
        viewModelScope.launch {
            libraryRepository.hiddenModules.collect { value ->
                hidden = value
                if (initialized) {
                    rebuildFullShelves()
                    applySnapshotToUi(keepActiveRows = true)
                }
            }
        }
        viewModelScope.launch {
            libraryRepository.favourites.collect { value ->
                favourites = value.toSet()
                _state.update { it.copy(favouritePackages = favourites) }
                if (initialized) {
                    applySnapshotToUi(keepActiveRows = true)
                }
            }
        }
        viewModelScope.launch {
            libraryRepository.links.collect { value ->
                links = value
                if (initialized) {
                    rebuildInstalledBadges()
                    applySnapshotToUi(keepActiveRows = true)
                }
            }
        }
        viewModelScope.launch {
            packageChanges.collect {
                if (!initialized) return@collect
                val scanned = runCatchingCancellable {
                    installedRepository.getInstalledModules(force = true)
                }.getOrNull() ?: return@collect
                installedRaw = scanned
                rebuildInstalledBadges()
                applySnapshotToUi(keepActiveRows = true)
            }
        }
        viewModelScope.launch {
            var skipNextEmptySnapshot = false
            exploreRepository.state.collect { stored ->
                val seenCleared = initialized && seenAt.isNotEmpty() && stored.seenAt.isEmpty()
                val snapCleared = initialized && snapshot.packages.isNotEmpty() && stored.snapshot.packages.isEmpty()
                seenAt = stored.seenAt
                when {
                    seenCleared -> {
                        skipNextEmptySnapshot = stored.snapshot.packages.isNotEmpty()
                        sessionStartedAtMillis = System.currentTimeMillis()
                        rebuildFrozenSnapshot(resetScrollToTop = true)
                    }
                    snapCleared -> {
                        if (skipNextEmptySnapshot) {
                            skipNextEmptySnapshot = false
                        } else {
                            sessionStartedAtMillis = System.currentTimeMillis()
                            rebuildFrozenSnapshot(resetScrollToTop = true)
                        }
                    }
                    else -> {
                        if (stored.snapshot.packages.isNotEmpty()) skipNextEmptySnapshot = false
                        if (initialized) {
                            _state.update { it.copy(sessionSeenPackages = computeSessionSeen()) }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.exploreCooldownDays.collect { days ->
                val changed = cooldownDays != days
                cooldownDays = days
                _state.update { it.copy(cooldownDays = days) }
                if (initialized && changed) {
                    sessionStartedAtMillis = System.currentTimeMillis()
                    rebuildFrozenSnapshot(resetScrollToTop = true)
                }
            }
        }
    }

    fun selectTab(index: Int) {
        _state.update { it.copy(selectedTabIndex = index.coerceIn(0, 1)) }
    }

    fun consumeRecentScroll(): Boolean = recentScrollGate.consume(_state.value.recentScrollTick)

    fun consumeStarredScroll(): Boolean = starredScrollGate.consume(_state.value.starredScrollTick)

    fun consumeSearchScroll(): Boolean = searchScrollGate.consume(_state.value.searchTick)

    fun onSearchQueryChange(query: String) {
        if (query == _state.value.searchQuery) return
        _state.update {
            it.copy(
                searchQuery = query,
                searchTick = if (query.isNotBlank()) it.searchTick + 1 else it.searchTick,
                searchResults = fullShelves.search(query),
            )
        }
    }

    fun clearSearch() {
        onSearchQueryChange("")
    }

    /**
     * Pull-to-refresh or tapping the Explore tab again: refreshes the catalog,
     * drops modules seen/installed/favourited so far, pulls in newly eligible
     * modules and scrolls both shelves back to the top.
     */
    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            hidden = libraryRepository.hiddenModules.first()
            favourites = libraryRepository.favourites.first().toSet()
            links = libraryRepository.links.first()
            seenAt = exploreRepository.seenAt.first()
            cooldownDays = settingsRepository.exploreCooldownDays.first()
            catalogLoader.load(
                hasIndex = index.isNotEmpty(),
                forceRefresh = true,
                forceScan = true,
                waitForScan = true,
                onCache = { modules, cachedInstalled ->
                    updateCatalog(modules, cachedInstalled)
                },
                onLoading = { loading, refreshing ->
                    _state.update {
                        it.copy(isLoading = loading, isRefreshing = refreshing, error = null)
                    }
                },
                onScanned = { modules ->
                    installedRaw = modules
                    rebuildInstalledBadges()
                },
                onRefreshed = { modules ->
                    updateCatalog(modules, null)
                    initialized = true
                    sessionStartedAtMillis = System.currentTimeMillis()
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            error = null,
                            favouritePackages = favourites,
                            cooldownDays = cooldownDays,
                        )
                    }
                    rebuildFrozenSnapshot(resetScrollToTop = true)
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            error = error?.let(loadFailedMessage),
                        )
                    }
                },
            )
        }
    }

    fun onOpenModule(module: Module, tabIndex: Int, visibleAnchorPackage: String?) {
        val pkg = module.packageName
        if (!visibleAnchorPackage.isNullOrBlank()) {
            saveAnchor(tabIndex, visibleAnchorPackage)
        }
        sessionOpenedPackages.add(pkg)
        _state.update { it.copy(sessionSeenPackages = computeSessionSeen()) }
    }

    fun ignoreModule(packageName: String) {
        sessionOpenedPackages.remove(packageName)
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = true) }
    }

    fun restoreIgnoredModule(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = false) }
    }

    fun saveAnchor(tabIndex: Int, packageName: String?) {
        val normalized = packageName?.trim()?.takeIf { it.isNotEmpty() }
        if (tabIndex == 1) {
            if (normalized == lastSavedStarredAnchor) return
            lastSavedStarredAnchor = normalized
            snapshot = snapshot.copy(starredAnchorPackage = normalized)
        } else {
            if (normalized == lastSavedRecentAnchor) return
            lastSavedRecentAnchor = normalized
            snapshot = snapshot.copy(recentAnchorPackage = normalized)
        }
        viewModelScope.launch { exploreRepository.saveAnchor(tabIndex, normalized) }
    }

    fun resetSeen() {
        sessionOpenedPackages.clear()
        sessionStartedAtMillis = System.currentTimeMillis()
        seenAt = emptyMap()
        _state.update {
            it.copy(
                sessionSeenPackages = emptySet(),
                message = resetDoneMessage(),
            )
        }
        if (initialized) {
            rebuildFrozenSnapshot(resetScrollToTop = true, clearSeenAtomically = true)
        } else {
            viewModelScope.launch { exploreRepository.clearSeen() }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    private fun loadInitial() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            hidden = libraryRepository.hiddenModules.first()
            favourites = libraryRepository.favourites.first().toSet()
            links = libraryRepository.links.first()
            seenAt = exploreRepository.seenAt.first()
            snapshot = exploreRepository.snapshot.first()
            cooldownDays = settingsRepository.exploreCooldownDays.first()
            lastSavedRecentAnchor = snapshot.recentAnchorPackage
            lastSavedStarredAnchor = snapshot.starredAnchorPackage
            _state.update {
                it.copy(
                    favouritePackages = favourites,
                    cooldownDays = cooldownDays,
                )
            }
            var restoredFromCache = false
            catalogLoader.load(
                hasIndex = index.isNotEmpty(),
                forceRefresh = false,
                forceScan = false,
                onCache = { modules, cachedInstalled ->
                    updateCatalog(modules, cachedInstalled)
                    initialized = true
                    restoredFromCache = true
                    applyInitialSnapshot()
                },
                onLoading = { loading, refreshing ->
                    _state.update {
                        it.copy(isLoading = loading, isRefreshing = refreshing, error = null)
                    }
                },
                onScanned = { modules ->
                    installedRaw = modules
                    rebuildInstalledBadges()
                    if (initialized) {
                        applySnapshotToUi(keepActiveRows = true)
                    }
                },
                onRefreshed = { modules ->
                    updateCatalog(modules, null)
                    initialized = true
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            error = null,
                        )
                    }
                    if (!restoredFromCache) {
                        applyInitialSnapshot()
                    } else if (snapshot.packages.isEmpty()) {
                        rebuildFrozenSnapshot(resetScrollToTop = true)
                    } else {
                        // Refresh metadata in place without disturbing the frozen reading position.
                        applySnapshotToUi(keepActiveRows = true)
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            error = error?.let(loadFailedMessage),
                        )
                    }
                },
            )
        }
    }

    private fun applyInitialSnapshot() {
        if (snapshot.packages.isEmpty()) {
            rebuildFrozenSnapshot(resetScrollToTop = true)
            return
        }
        val shelves = resolveCurrentSnapshot(keepActiveRows = false)
        val recentTarget = ExploreDeck.resolveAnchorIndex(
            orderedPackages = snapshot.packages,
            displayedPackages = shelves.recentlyUpdated.map { it.packageName },
            anchorPackage = snapshot.recentAnchorPackage,
        )
        val starredReference = snapshot.packages
            .mapNotNull { byPackage[it] }
            .sortedWith(compareByDescending<Module> { it.stars }.thenBy { it.title })
            .map { it.packageName }
        val starredTarget = ExploreDeck.resolveAnchorIndex(
            orderedPackages = starredReference,
            displayedPackages = shelves.mostStarred.map { it.packageName },
            anchorPackage = snapshot.starredAnchorPackage,
        )
        _state.update { current ->
            current.copy(
                isLoading = false,
                error = null,
                recentlyUpdated = shelves.recentlyUpdated,
                mostStarred = shelves.mostStarred,
                sessionSeenPackages = computeSessionSeen(),
                recentScrollIndex = recentTarget,
                recentScrollTick = current.recentScrollTick + 1,
                starredScrollIndex = starredTarget,
                starredScrollTick = current.starredScrollTick + 1,
            )
        }
    }

    private fun rebuildFrozenSnapshot(
        resetScrollToTop: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        clearSeenAtomically: Boolean = false,
    ) {
        sessionOpenedPackages.clear()
        val fresh = ExploreDeck.buildFresh(
            index = index,
            hidden = hidden,
            installedPackages = installedPackages,
            favouritePackages = favourites,
            seenAtMillis = seenAt,
            cooldownDays = cooldownDays,
            nowMillis = nowMillis,
        )
        val shelves = ExploreDeck.shelvesFrom(fresh)
        val packages = fresh.map { it.packageName }
        snapshot = ExploreSnapshot(
            packages = packages,
            recentAnchorPackage = null,
            starredAnchorPackage = null,
        )
        lastSavedRecentAnchor = null
        lastSavedStarredAnchor = null
        viewModelScope.launch {
            if (clearSeenAtomically) {
                exploreRepository.resetSeenAndSaveSnapshot(
                    packages = packages,
                    recentAnchorPackage = null,
                    starredAnchorPackage = null,
                )
            } else {
                exploreRepository.saveSnapshot(
                    packages = packages,
                    recentAnchorPackage = null,
                    starredAnchorPackage = null,
                )
            }
        }
        _state.update { current ->
            current.copy(
                recentlyUpdated = shelves.recentlyUpdated,
                mostStarred = shelves.mostStarred,
                sessionSeenPackages = emptySet(),
                recentScrollIndex = if (resetScrollToTop) 0 else current.recentScrollIndex,
                recentScrollTick = if (resetScrollToTop) current.recentScrollTick + 1 else current.recentScrollTick,
                starredScrollIndex = if (resetScrollToTop) 0 else current.starredScrollIndex,
                starredScrollTick = if (resetScrollToTop) current.starredScrollTick + 1 else current.starredScrollTick,
            )
        }
    }

    private fun applySnapshotToUi(keepActiveRows: Boolean) {
        val shelves = resolveCurrentSnapshot(keepActiveRows = keepActiveRows)
        _state.update { current ->
            current.copy(
                recentlyUpdated = shelves.recentlyUpdated,
                mostStarred = shelves.mostStarred,
                sessionSeenPackages = computeSessionSeen(),
            )
        }
    }

    private fun resolveCurrentSnapshot(
        keepActiveRows: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) = ExploreDeck.resolveSnapshot(
        index = index,
        snapshotPackages = snapshot.packages,
        hidden = hidden,
        installedPackages = installedPackages,
        favouritePackages = favourites,
        seenAtMillis = seenAt,
        sessionKeptPackages = if (keepActiveRows) {
            sessionOpenedPackages + _state.value.recentlyUpdated.map { it.packageName }
        } else {
            sessionOpenedPackages
        },
        cooldownDays = cooldownDays,
        nowMillis = nowMillis,
    )

    private fun updateCatalog(modules: List<Module>, cachedInstalled: List<InstalledModule>?) {
        index = modules
        byPackage = modules.associateBy { it.packageName }
        cachedInstalled?.let { installedRaw = it }
        rebuildFullShelves()
        rebuildInstalledBadges()
    }

    private fun rebuildFullShelves() {
        fullShelves = HomeShelves.build(index, hidden)
        _state.update { current ->
            current.copy(searchResults = fullShelves.search(current.searchQuery))
        }
    }

    private fun rebuildInstalledBadges() {
        installedPackages = repoPackagesOf(installedRaw, byPackage, links)
        _state.update { it.copy(installedPackages = installedPackages) }
    }

    private fun computeSessionSeen(): Set<String> = buildSet {
        addAll(sessionOpenedPackages)
        for ((pkg, ts) in seenAt) {
            if (ts >= sessionStartedAtMillis) add(pkg)
        }
    }

    companion object {
        fun factory(container: AppContainer) = viewModelFactory {
            initializer { ExploreViewModel(container) }
        }
    }
}

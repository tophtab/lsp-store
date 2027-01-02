package io.github.tophtab.lspstore.ui.screens.explore

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreDeck
import io.github.tophtab.lspstore.domain.model.ExploreSnapshot
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.CatalogBrowseController
import io.github.tophtab.lspstore.ui.CatalogLoader
import io.github.tophtab.lspstore.ui.RefreshScrollGate
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val searchMostStarred: List<Module> = emptyList(),
    val searchTick: Int = 0,
    val selectedTabIndex: Int = 0,
    val cooldownDays: Int = ExploreCooldown.DEFAULT_DAYS,
    val recentScrollIndex: Int = 0,
    val recentScrollTick: Int = 0,
    val starredScrollIndex: Int = 0,
    val starredScrollTick: Int = 0,
    val message: String? = null,
)

class ExploreViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val installedRepository = container.installedRepository
    private val libraryRepository = container.libraryRepository
    private val settingsRepository = container.settingsRepository
    private val exploreRepository = container.exploreRepository
    private val installer = container.installer
    private val appContext = container.appContext
    private val catalogLoader = CatalogLoader(moduleRepository, installedRepository)

    private val _state = MutableStateFlow(ExploreUiState())
    val state = _state.asStateFlow()

    private var favourites: Set<String> = emptySet()
    private var seenAt: Map<String, Long> = emptyMap()
    private var snapshot: ExploreSnapshot = ExploreSnapshot()
    private var cooldownDays: Int = ExploreCooldown.DEFAULT_DAYS
    private var initialized: Boolean = false
    private var loadJob: Job? = null
    private var deckJob: Job? = null
    private var deckGeneration: Long = 0L

    private val recentScrollGate = RefreshScrollGate()
    private val starredScrollGate = RefreshScrollGate()

    /** Packages opened in this Explore session so returning from Detail never shifts the list. */
    private val sessionOpenedPackages = mutableSetOf<String>()
    private var sessionStartedAtMillis: Long = System.currentTimeMillis()
    private var lastSavedRecentAnchor: String? = null
    private var lastSavedStarredAnchor: String? = null

    private val browse =
        CatalogBrowseController(
            scope = viewModelScope,
            installedRepository = installedRepository,
            installer = installer,
            readSearchQuery = { _state.value.searchQuery },
            onSearchQueryChanged = { query, bumpTick, clearResults ->
                _state.update {
                    it.copy(
                        searchQuery = query,
                        searchTick = if (bumpTick) it.searchTick + 1 else it.searchTick,
                        searchResults = if (clearResults) emptyList() else it.searchResults,
                        searchMostStarred = if (clearResults) emptyList() else it.searchMostStarred,
                    )
                }
            },
            onSearchResults = { query, shelves ->
                _state.update { current ->
                    if (current.searchQuery != query) {
                        current
                    } else {
                        current.copy(
                            searchResults = shelves.recentlyUpdated,
                            searchMostStarred = shelves.mostStarred,
                        )
                    }
                }
            },
            onInstalledPackagesChanged = { installedPackages ->
                _state.update { it.copy(installedPackages = installedPackages) }
            },
            buildShelvesEagerly = false,
            shouldHandleLiveUpdates = { initialized },
            onLiveInstalledReloaded = { applySnapshotToUi(keepActiveRows = true) },
            scopeIndex = moduleRepository.scopeIndex,
            resolveScopeLabels = container.scopeLabelResolver::resolveInstalledLabels,
        )

    init {
        loadInitial()
        viewModelScope.launch {
            libraryRepository.hiddenModules.collect { value ->
                browse.updateHidden(value)
                if (initialized) {
                    browse.rebuildShelves()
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
                browse.updateLinks(value)
                if (initialized) {
                    browse.rebuildInstalledBadges()
                    applySnapshotToUi(keepActiveRows = true)
                }
            }
        }
        viewModelScope.launch {
            var hadStoredSeen = false
            var hadStoredSnapshot = false
            exploreRepository.state.collect { stored ->
                val cleared =
                    initialized && (
                        (hadStoredSeen && stored.seenAt.isEmpty()) ||
                            (hadStoredSnapshot && stored.snapshot.packages.isEmpty())
                    )
                hadStoredSeen = stored.seenAt.isNotEmpty()
                hadStoredSnapshot = stored.snapshot.packages.isNotEmpty()
                seenAt = stored.seenAt
                if (cleared) {
                    sessionStartedAtMillis = System.currentTimeMillis()
                    rebuildFrozenSnapshot(resetScrollToTop = true)
                } else if (initialized) {
                    _state.update { it.copy(sessionSeenPackages = computeSessionSeen()) }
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

    fun consumeSearchScroll(): Boolean = browse.consumeSearchScroll(_state.value.searchTick)

    fun onSearchQueryChange(query: String) = browse.onSearchQueryChange(query)

    fun clearSearch() = browse.clearSearch()

    fun refresh() = load(force = true)

    private fun loadInitial() = load(force = false)

    private fun load(force: Boolean) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                browse.updateHidden(libraryRepository.hiddenModules.first())
                favourites = libraryRepository.favourites.first().toSet()
                browse.updateLinks(libraryRepository.links.first())
                val stored = exploreRepository.state.first()
                seenAt = stored.seenAt
                if (!force) {
                    snapshot = stored.snapshot
                    lastSavedRecentAnchor = snapshot.recentAnchorPackage
                    lastSavedStarredAnchor = snapshot.starredAnchorPackage
                }
                cooldownDays = settingsRepository.exploreCooldownDays.first()
                if (!force) {
                    _state.update { it.copy(favouritePackages = favourites, cooldownDays = cooldownDays) }
                }
                var restoredFromCache = false
                catalogLoader.load(
                    hasIndex = browse.index.isNotEmpty(),
                    forceRefresh = force,
                    forceScan = force,
                    waitForScan = force,
                    onCache = { modules, cachedInstalled ->
                        browse.updateCatalog(modules, cachedInstalled)
                        if (!force) {
                            initialized = true
                            restoredFromCache = true
                            applyInitialSnapshot()
                        }
                    },
                    onLoading = { loading, refreshing ->
                        _state.update { it.copy(isLoading = loading, isRefreshing = refreshing, error = null) }
                    },
                    onScanned = { modules ->
                        browse.updateInstalled(modules)
                        browse.rebuildInstalledBadges()
                        if (!force && initialized) applySnapshotToUi(keepActiveRows = true)
                    },
                    onRefreshed = { modules ->
                        if (modules !== browse.index) browse.updateCatalog(modules)
                        initialized = true
                        if (force) sessionStartedAtMillis = System.currentTimeMillis()
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = null,
                                favouritePackages = if (force) favourites else it.favouritePackages,
                                cooldownDays = if (force) cooldownDays else it.cooldownDays,
                            )
                        }
                        when {
                            force -> rebuildFrozenSnapshot(resetScrollToTop = true)
                            !restoredFromCache -> applyInitialSnapshot()
                            snapshot.packages.isEmpty() -> rebuildFrozenSnapshot(resetScrollToTop = true)
                            else -> applySnapshotToUi(keepActiveRows = true)
                        }
                    },
                    onFailure = { error ->
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = error?.toUserMessage(appContext, R.string.home_load_failed),
                            )
                        }
                    },
                )
            }
    }

    fun onOpenModule(
        module: Module,
        tabIndex: Int,
        visibleAnchorPackage: String?,
    ) {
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

    fun saveAnchor(
        tabIndex: Int,
        packageName: String?,
    ) {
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
                message = appContext.getString(R.string.explore_reset_done),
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

    private fun applyInitialSnapshot() {
        val snap = snapshot
        if (snap.packages.isEmpty()) {
            rebuildFrozenSnapshot(resetScrollToTop = true)
            return
        }
        val gen = ++deckGeneration
        val currentIndex = browse.index
        val currentByPackage = browse.byPackage
        val currentHidden = browse.hidden
        val currentInstalled = browse.installedPackages
        val currentFavourites = favourites
        val currentSeenAt = seenAt
        val currentKept = sessionOpenedPackages.toSet()
        val currentCooldown = cooldownDays
        val nowMillis = System.currentTimeMillis()
        deckJob?.cancel()
        deckJob =
            viewModelScope.launch {
                val (shelves, recentTarget, starredTarget) =
                    withContext(Dispatchers.Default) {
                        val resolved =
                            ExploreDeck.resolveSnapshot(
                                index = currentIndex,
                                snapshotPackages = snap.packages,
                                hidden = currentHidden,
                                installedPackages = currentInstalled,
                                favouritePackages = currentFavourites,
                                seenAtMillis = currentSeenAt,
                                sessionKeptPackages = currentKept,
                                cooldownDays = currentCooldown,
                                nowMillis = nowMillis,
                                byPackage = currentByPackage,
                            )
                        val recent =
                            ExploreDeck.resolveAnchorIndex(
                                orderedPackages = snap.packages,
                                displayedPackages = resolved.recentlyUpdated.map { it.packageName },
                                anchorPackage = snap.recentAnchorPackage,
                            )
                        val starredDisplayed = resolved.mostStarred.map { it.packageName }
                        val starredAnchor = snap.starredAnchorPackage
                        val starredExact = if (starredAnchor.isNullOrBlank()) -1 else starredDisplayed.indexOf(starredAnchor)
                        val starred =
                            when {
                                starredAnchor.isNullOrBlank() || starredDisplayed.isEmpty() -> {
                                    0
                                }

                                starredExact >= 0 -> {
                                    starredExact
                                }

                                else -> {
                                    val starredReference =
                                        snap.packages
                                            .mapNotNull { currentByPackage[it] }
                                            .sortedWith(compareByDescending<Module> { it.stars }.thenBy { it.title })
                                            .map { it.packageName }
                                    ExploreDeck.resolveAnchorIndex(
                                        orderedPackages = starredReference,
                                        displayedPackages = starredDisplayed,
                                        anchorPackage = starredAnchor,
                                    )
                                }
                            }
                        Triple(resolved, recent, starred)
                    }
                if (deckGeneration != gen) return@launch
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
    }

    private fun rebuildFrozenSnapshot(
        resetScrollToTop: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        clearSeenAtomically: Boolean = false,
    ) {
        sessionOpenedPackages.clear()
        val gen = ++deckGeneration
        val currentIndex = browse.index
        val currentHidden = browse.hidden
        val currentInstalled = browse.installedPackages
        val currentFavourites = favourites
        val currentSeenAt = seenAt
        val currentCooldown = cooldownDays
        deckJob?.cancel()
        deckJob =
            viewModelScope.launch {
                val (shelves, packages) =
                    withContext(Dispatchers.Default) {
                        val fresh =
                            ExploreDeck.buildFresh(
                                index = currentIndex,
                                hidden = currentHidden,
                                installedPackages = currentInstalled,
                                favouritePackages = currentFavourites,
                                seenAtMillis = currentSeenAt,
                                cooldownDays = currentCooldown,
                                nowMillis = nowMillis,
                            )
                        ExploreDeck.shelvesFrom(fresh) to fresh.map { it.packageName }
                    }
                if (deckGeneration != gen) {
                    if (clearSeenAtomically) viewModelScope.launch { exploreRepository.clearSeen() }
                    return@launch
                }
                snapshot =
                    ExploreSnapshot(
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
    }

    private fun applySnapshotToUi(keepActiveRows: Boolean) {
        val gen = ++deckGeneration
        val currentIndex = browse.index
        val currentByPackage = browse.byPackage
        val snapPackages = snapshot.packages
        val currentHidden = browse.hidden
        val currentInstalled = browse.installedPackages
        val currentFavourites = favourites
        val currentSeenAt = seenAt
        val currentKept =
            if (keepActiveRows) {
                sessionOpenedPackages + _state.value.recentlyUpdated.map { it.packageName }
            } else {
                sessionOpenedPackages.toSet()
            }
        val currentCooldown = cooldownDays
        val nowMillis = System.currentTimeMillis()
        deckJob?.cancel()
        deckJob =
            viewModelScope.launch {
                val shelves =
                    withContext(Dispatchers.Default) {
                        ExploreDeck.resolveSnapshot(
                            index = currentIndex,
                            snapshotPackages = snapPackages,
                            hidden = currentHidden,
                            installedPackages = currentInstalled,
                            favouritePackages = currentFavourites,
                            seenAtMillis = currentSeenAt,
                            sessionKeptPackages = currentKept,
                            cooldownDays = currentCooldown,
                            nowMillis = nowMillis,
                            byPackage = currentByPackage,
                        )
                    }
                if (deckGeneration != gen) return@launch
                _state.update { current ->
                    current.copy(
                        recentlyUpdated = shelves.recentlyUpdated,
                        mostStarred = shelves.mostStarred,
                        sessionSeenPackages = computeSessionSeen(),
                    )
                }
            }
    }

    private fun computeSessionSeen(): Set<String> =
        buildSet {
            addAll(sessionOpenedPackages)
            for ((pkg, ts) in seenAt) {
                if (ts >= sessionStartedAtMillis) add(pkg)
            }
        }
}

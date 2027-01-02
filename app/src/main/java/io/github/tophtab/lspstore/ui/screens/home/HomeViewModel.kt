package io.github.tophtab.lspstore.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.CatalogBrowseController
import io.github.tophtab.lspstore.ui.CatalogLoader
import io.github.tophtab.lspstore.ui.RefreshScrollGate
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val recentlyUpdated: List<Module> = emptyList(),
    val mostStarred: List<Module> = emptyList(),
    val installedPackages: Set<String> = emptySet(),
    val favouritePackages: Set<String> = emptySet(),
    val searchQuery: String = "",
    val searchResults: List<Module> = emptyList(),
    val searchMostStarred: List<Module> = emptyList(),
    /**
     * Bumped whenever the search text changes, so a new result list starts at
     * the top instead of inheriting the offset of the previous one.
     */
    val searchTick: Int = 0,
    /**
     * Which shelf the user picked. Kept here rather than in the screen's
     * `remember`: it decides which list the scroll position belongs to, so it
     * has to survive the trip to a module page along with the position itself.
     */
    val selectedTabIndex: Int = 0,
    /**
     * Bumped whenever a load finishes, including the first load of the process.
     * A completed load is a new dataset, so the screen shows it from its first
     * item instead of keeping an offset that belonged to the previous data.
     */
    val refreshTick: Int = 0,
)

class HomeViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val installedRepository = container.installedRepository
    private val libraryRepository = container.libraryRepository
    private val installer = container.installer
    private val catalogLoader = CatalogLoader(moduleRepository, installedRepository)

    private val _state = MutableStateFlow(HomeUiState())
    val state = _state.asStateFlow()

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
                        // Clearing the field reveals the ordinary shelves again; only a
                        // new search owes the result list a reset.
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
            onShelvesChanged = { built ->
                _state.update {
                    it.copy(
                        recentlyUpdated = built.recentlyUpdated,
                        mostStarred = built.mostStarred,
                    )
                }
            },
            scopeIndex = moduleRepository.scopeIndex,
            resolveScopeLabels = container.scopeLabelResolver::resolveInstalledLabels,
        )

    private var loadJob: Job? = null
    private val refreshScrollGate = RefreshScrollGate()

    init {
        viewModelScope.launch {
            libraryRepository.links.collect {
                browse.updateLinks(it)
                browse.rebuildInstalledBadges()
            }
        }
        viewModelScope.launch {
            // Ignoring a module, by package or by keyword, hides it from every
            // shelf and from search, but not from the installed tab: the package
            // is still installed and still needs managing.
            libraryRepository.hiddenModules.collect {
                browse.updateHidden(it)
                browse.rebuildShelves()
            }
        }
        viewModelScope.launch {
            libraryRepository.favourites.collect { favourites ->
                _state.update { it.copy(favouritePackages = favourites.toSet()) }
            }
        }
        load(force = false)
    }

    fun refresh() = load(force = true)

    fun selectTab(index: Int) {
        _state.update { it.copy(selectedTabIndex = index.coerceAtLeast(0)) }
    }

    /**
     * Whether the finished refresh that produced the current
     * [HomeUiState.refreshTick] still owes the list a scroll back to the top.
     * Asking the view model (which outlives the composition) rather than
     * remembering the tick in the screen is what keeps a trip to a module page
     * from scrolling the list: the screen comes back as a fresh composition and
     * launches its effect with the same tick again.
     */
    fun consumeRefreshScroll(): Boolean = refreshScrollGate.consume(_state.value.refreshTick)

    /**
     * Whether the current [HomeUiState.searchTick] still owes the result list a
     * scroll back to the top. The gate lives here for the same reason as the
     * refresh one: rebuilding the screen on the way back from a module page
     * re-launches the effect with a tick it already acted on.
     */
    fun consumeSearchScroll(): Boolean = browse.consumeSearchScroll(_state.value.searchTick)

    fun onSearchQueryChange(query: String) = browse.onSearchQueryChange(query)

    fun clearSearch() = browse.clearSearch()

    /**
     * Hides [packageName] from both shelves and from search. The ignored-modules
     * stream collected above rebuilds the lists, so the card disappears as soon
     * as the preference write lands.
     */
    fun ignoreModule(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = true) }
    }

    fun restoreIgnoredModule(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = false) }
    }

    private fun load(force: Boolean) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                catalogLoader.load(
                    hasIndex = browse.index.isNotEmpty(),
                    forceRefresh = force,
                    forceScan = false,
                    onCache = { modules, cachedInstalled ->
                        browse.updateCatalog(modules, cachedInstalled)
                    },
                    onLoading = { loading, refreshing ->
                        _state.update {
                            it.copy(isLoading = loading, isRefreshing = refreshing, error = null)
                        }
                    },
                    onScanned = { modules ->
                        browse.updateInstalled(modules)
                        browse.rebuildInstalledBadges()
                    },
                    onPartial = { modules ->
                        browse.updateCatalog(modules)
                        _state.update { it.copy(isLoading = false, error = null) }
                    },
                    onRefreshed = { modules ->
                        val unchanged = modules === browse.index
                        if (!unchanged) browse.updateCatalog(modules)
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = null,
                                refreshTick = if (force || !unchanged) it.refreshTick + 1 else it.refreshTick,
                            )
                        }
                    },
                    onFailure = { error ->
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = error?.toUserMessage(container.appContext, R.string.home_load_failed),
                            )
                        }
                    },
                )
            }
    }
}

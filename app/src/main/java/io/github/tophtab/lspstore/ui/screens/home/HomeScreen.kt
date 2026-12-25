package io.github.tophtab.lspstore.ui.screens.home

import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.appViewModel
import io.github.tophtab.lspstore.ui.components.CatalogBrowseScaffold
import io.github.tophtab.lspstore.ui.components.ModuleCardStatus
import io.github.tophtab.lspstore.ui.components.rememberModuleListExitState

@Composable
fun HomeScreen(
    onOpenModule: (String) -> Unit,
    onOpenFavourites: () -> Unit,
    onOpenIgnoredModules: () -> Unit,
    reselectTick: Int = 0,
) {
    val viewModel = appViewModel(::HomeViewModel)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recentListState = rememberLazyStaggeredGridState()
    val starredListState = rememberLazyStaggeredGridState()
    val searchListState = rememberLazyStaggeredGridState()

    val resolvedTab = state.selectedTabIndex.coerceIn(0, 1)
    val activeListState = if (resolvedTab == 1) starredListState else recentListState
    val activeFeed = if (resolvedTab == 1) state.mostStarred else state.recentlyUpdated

    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) {
            if (state.searchQuery.isNotBlank()) {
                searchListState.animateScrollToItem(0)
            } else {
                activeListState.animateScrollToItem(0)
            }
            viewModel.refresh()
        }
    }

    // A completed load is a new dataset, so the list starts at its first item
    // instead of keeping an offset that belonged to the old data. The first
    // load of the process counts too. The view model hands that scroll out once
    // per load; returning from a module page with the same tick does not replay
    // it. If a load finishes while the user is on a module page, the new
    // dataset is shown from the top when the list returns.
    // Jump instead of animate: the refreshed feed can add cards above the card
    // that was at the top of the viewport, and animateScrollToItem would return
    // without moving while item 0 is still visible. The lazy list would then
    // anchor on the old first card and hide the new ones above it.
    LaunchedEffect(state.refreshTick) {
        if (!viewModel.consumeRefreshScroll()) return@LaunchedEffect
        if (state.searchQuery.isNotBlank()) {
            if (state.searchResults.isNotEmpty()) searchListState.scrollToItem(0)
        } else {
            if (activeFeed.isNotEmpty()) activeListState.scrollToItem(0)
            val inactiveState = if (resolvedTab == 1) recentListState else starredListState
            inactiveState.requestScrollToItem(0)
        }
    }

    // A new query is a new result list; the previous offset belongs to the old
    // one. The view model hands the reset out once per query change, so coming
    // back from a module page (same tick, fresh composition) keeps the position
    // the user left, exactly like the refresh scroll above. The reset also runs
    // when the new query has no hits: the state is reset while the empty box is
    // showing, so a later refresh that adds hits does not reveal them mid-list.
    LaunchedEffect(state.searchTick) {
        if (!viewModel.consumeSearchScroll()) return@LaunchedEffect
        if (state.searchQuery.isNotBlank()) {
            searchListState.scrollToItem(0)
        }
    }

    // The segmented control is both the shelf picker and the search ordering.
    // Switching it shows a different view of the list, so start that view at
    // the top. The sentinel is saveable so a trip to a module page (same
    // selection, fresh composition) keeps the position instead.
    var settledTab by rememberSaveable { mutableIntStateOf(resolvedTab) }
    LaunchedEffect(resolvedTab) {
        if (resolvedTab != settledTab) {
            settledTab = resolvedTab
            activeListState.scrollToItem(0)
            searchListState.scrollToItem(0)
        }
    }

    val searchResults = remember(resolvedTab, state.searchResults) {
        if (resolvedTab == 1) {
            // The "Most starred" tab also controls search ordering.
            state.searchResults.sortedByDescending { it.stars }
        } else {
            // HomeViewModel already sorts by last update.
            state.searchResults
        }
    }
    val feedExit = rememberModuleListExitState(activeFeed, key = resolvedTab)
    val searchExit = rememberModuleListExitState(
        searchResults,
        key = state.searchQuery to resolvedTab,
    )

    CatalogBrowseScaffold(
        isLoading = state.isLoading,
        isRefreshing = state.isRefreshing,
        error = state.error,
        searchQuery = state.searchQuery,
        selectedTabIndex = resolvedTab,
        feedExit = feedExit,
        searchExit = searchExit,
        feedGridState = activeListState,
        searchGridState = searchListState,
        emptyMessage = stringResource(R.string.home_no_modules),
        emptyActionLabel = stringResource(R.string.action_refresh),
        onEmptyAction = viewModel::refresh,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onClearSearch = viewModel::clearSearch,
        onSelectTab = { index ->
            if (index != resolvedTab) {
                (if (index == 1) starredListState else recentListState).requestScrollToItem(0)
                searchListState.requestScrollToItem(0)
            }
            viewModel.selectTab(index)
        },
        onRefresh = viewModel::refresh,
        onOpenFavourites = onOpenFavourites,
        onOpenIgnoredModules = onOpenIgnoredModules,
        onOpenModule = { module, _ -> onOpenModule(module.packageName) },
        onIgnoreModule = viewModel::ignoreModule,
        onUndoIgnoreModule = viewModel::restoreIgnoredModule,
        cardStatus = { module, _ ->
            when {
                module.packageName in state.installedPackages -> ModuleCardStatus.INSTALLED
                module.packageName in state.favouritePackages -> ModuleCardStatus.FAVOURITE
                else -> null
            }
        },
        showHeaderWhenFeedEmpty = true,
    )
}

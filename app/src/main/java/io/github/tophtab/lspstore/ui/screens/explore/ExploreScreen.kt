package io.github.tophtab.lspstore.ui.screens.explore

import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.appViewModel
import io.github.tophtab.lspstore.ui.components.CatalogBrowseScaffold
import io.github.tophtab.lspstore.ui.components.ModuleCardStatus
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.components.rememberModuleListExitState
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun ExploreScreen(
    onOpenModule: (String) -> Unit,
    onOpenFavourites: () -> Unit,
    onOpenIgnoredModules: () -> Unit,
    reselectTick: Int = 0,
) {
    val viewModel = appViewModel(::ExploreViewModel)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val recentGridState = rememberLazyStaggeredGridState()
    val starredGridState = rememberLazyStaggeredGridState()
    val searchGridState = rememberLazyStaggeredGridState()

    val resolvedTab = state.selectedTabIndex.coerceIn(0, 1)
    val searching = state.searchQuery.isNotBlank()
    val activeGridState = if (resolvedTab == 1) starredGridState else recentGridState
    val activeFeed = if (resolvedTab == 1) state.mostStarred else state.recentlyUpdated
    val searchResults =
        remember(resolvedTab, state.searchResults) {
            if (resolvedTab == 1) {
                state.searchResults.sortedByDescending { it.stars }
            } else {
                state.searchResults
            }
        }

    val feedExit = rememberModuleListExitState(activeFeed, key = "explore-$resolvedTab")
    val searchExit =
        rememberModuleListExitState(
            searchResults,
            key = state.searchQuery to resolvedTab,
        )
    val latestDisplayed by rememberUpdatedState(feedExit.items)

    var recentAnchorReady by rememberSaveable { mutableStateOf(false) }
    var starredAnchorReady by rememberSaveable { mutableStateOf(false) }

    ToastMessageEffect(
        message = state.message,
        onConsumed = viewModel::clearMessage,
    )

    // Re-selecting the Explore tab scrolls back to the top and refreshes the feed.
    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) {
            if (state.searchQuery.isNotBlank()) {
                searchGridState.animateScrollToItem(0)
            } else {
                activeGridState.animateScrollToItem(0)
            }
            viewModel.refresh()
        }
    }

    // Restore each shelf's saved anchor (or jump back to 0 on refresh/reset)
    // once that shelf is actually composed.
    LaunchedEffect(state.recentScrollTick, state.isLoading, resolvedTab, searching) {
        if (state.isLoading || resolvedTab != 0 || searching) return@LaunchedEffect
        if (viewModel.consumeRecentScroll() && state.recentlyUpdated.isNotEmpty()) {
            val target = state.recentScrollIndex.coerceIn(0, state.recentlyUpdated.lastIndex)
            recentGridState.scrollToItem(target)
        }
        recentAnchorReady = true
    }

    LaunchedEffect(state.starredScrollTick, state.isLoading, resolvedTab, searching) {
        if (state.isLoading || resolvedTab != 1 || searching) return@LaunchedEffect
        if (viewModel.consumeStarredScroll() && state.mostStarred.isNotEmpty()) {
            val target = state.starredScrollIndex.coerceIn(0, state.mostStarred.lastIndex)
            starredGridState.scrollToItem(target)
        }
        starredAnchorReady = true
    }

    LaunchedEffect(state.searchTick) {
        if (!viewModel.consumeSearchScroll()) return@LaunchedEffect
        if (state.searchQuery.isNotBlank()) {
            searchGridState.scrollToItem(0)
        }
    }

    val activeAnchorReady = if (resolvedTab == 1) starredAnchorReady else recentAnchorReady

    // Persist the top visible module after each user scroll settles, never
    // before the shelf's initial anchor restoration finishes.
    LaunchedEffect(activeGridState, resolvedTab, activeAnchorReady, searching) {
        if (!activeAnchorReady || searching) return@LaunchedEffect
        var sawScroll = false
        snapshotFlow { activeGridState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling) {
                    sawScroll = true
                } else if (sawScroll) {
                    sawScroll = false
                    val anchor = latestDisplayed.getOrNull(activeGridState.firstVisibleItemIndex)?.packageName
                    if (anchor != null) viewModel.saveAnchor(resolvedTab, anchor)
                }
            }
    }

    fun statusFor(
        pkg: String,
        fromSearch: Boolean,
    ): ModuleCardStatus? =
        when {
            pkg in state.installedPackages -> ModuleCardStatus.INSTALLED
            fromSearch -> null
            pkg in state.favouritePackages -> ModuleCardStatus.FAVOURITE
            pkg in state.sessionSeenPackages -> ModuleCardStatus.SEEN
            else -> null
        }

    CatalogBrowseScaffold(
        isLoading = state.isLoading,
        isRefreshing = state.isRefreshing,
        error = state.error,
        searchQuery = state.searchQuery,
        selectedTabIndex = resolvedTab,
        feedExit = feedExit,
        searchExit = searchExit,
        feedGridState = activeGridState,
        searchGridState = searchGridState,
        emptyMessage =
            pluralStringResource(
                R.plurals.explore_empty,
                state.cooldownDays,
                state.cooldownDays,
            ),
        emptyActionLabel = stringResource(R.string.explore_reset_seen),
        onEmptyAction = viewModel::resetSeen,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onClearSearch = viewModel::clearSearch,
        onSelectTab = viewModel::selectTab,
        onRefresh = viewModel::refresh,
        onOpenFavourites = onOpenFavourites,
        onOpenIgnoredModules = onOpenIgnoredModules,
        onOpenModule = { module, fromSearch ->
            val anchor =
                if (!fromSearch && activeAnchorReady) {
                    latestDisplayed.getOrNull(activeGridState.firstVisibleItemIndex)?.packageName
                } else {
                    null
                }
            if (!fromSearch) {
                viewModel.onOpenModule(module, resolvedTab, visibleAnchorPackage = anchor)
            }
            onOpenModule(module.packageName)
        },
        onIgnoreModule = viewModel::ignoreModule,
        onUndoIgnoreModule = viewModel::restoreIgnoredModule,
        cardStatus = { module, fromSearch -> statusFor(module.packageName, fromSearch) },
        cardDimmed = { module, fromSearch ->
            !fromSearch && statusFor(module.packageName, fromSearch = false) != null
        },
        showHeaderWhenFeedEmpty = true,
    )
}

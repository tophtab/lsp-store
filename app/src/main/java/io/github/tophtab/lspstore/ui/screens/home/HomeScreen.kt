package io.github.tophtab.lspstore.ui.screens.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.MODULE_ITEM_FADE_MILLIS
import io.github.tophtab.lspstore.ui.components.MODULE_ITEM_PLACEMENT_MILLIS
import io.github.tophtab.lspstore.ui.components.ModuleCard
import io.github.tophtab.lspstore.ui.components.ModuleListExit
import io.github.tophtab.lspstore.ui.components.ModuleListExitState
import io.github.tophtab.lspstore.ui.components.PullToRefreshBox
import io.github.tophtab.lspstore.ui.components.rememberModuleListExitState
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiEmpty
import io.github.tophtab.lspstore.ui.design.KomiError
import io.github.tophtab.lspstore.ui.design.KomiLoading
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSegmented
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.rootContentWindowInsets
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

@Composable
fun HomeScreen(
    onOpenModule: (String) -> Unit,
    onOpenFavourites: () -> Unit,
    onOpenIgnoredModules: () -> Unit,
    onOpenPopular: () -> Unit = {},
    reselectTick: Int = 0,
) {
    val container = LocalAppContainer.current
    val viewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(container))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyStaggeredGridState()
    val searchListState = rememberLazyStaggeredGridState()
    val focusManager = LocalFocusManager.current

    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) {
            if (state.searchQuery.isNotBlank()) {
                searchListState.animateScrollToItem(0)
            } else {
                listState.animateScrollToItem(0)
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
    LaunchedEffect(state.refreshTick) {
        if (!viewModel.consumeRefreshScroll()) return@LaunchedEffect
        if (state.searchQuery.isNotBlank()) {
            if (state.searchResults.isNotEmpty()) searchListState.animateScrollToItem(0)
        } else if (state.recentlyUpdated.isNotEmpty()) {
            listState.animateScrollToItem(0)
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

    val tabs = buildList {
        add(
            HomeTab(
                label = stringResource(R.string.home_section_recently_updated),
                modules = state.recentlyUpdated,
            ),
        )
        add(
            HomeTab(
                label = stringResource(R.string.home_section_most_starred),
                modules = state.mostStarred,
            ),
        )
    }
    val resolvedTab = state.selectedTabIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))

    // The segmented control is both the shelf picker and the search ordering.
    // Switching it shows a different view of the list, so start that view at
    // the top. The sentinel is saveable so a trip to a module page (same
    // selection, fresh composition) keeps the position instead.
    var settledTab by rememberSaveable { mutableIntStateOf(resolvedTab) }
    LaunchedEffect(resolvedTab) {
        if (resolvedTab != settledTab) {
            settledTab = resolvedTab
            listState.scrollToItem(0)
            searchListState.scrollToItem(0)
        }
    }

    val searching = state.searchQuery.isNotBlank()
    val searchResults = if (resolvedTab == 1) {
        // The "Most starred" tab also controls search ordering.
        state.searchResults.sortedByDescending { it.stars }
    } else {
        // HomeViewModel already sorts by last update.
        state.searchResults
    }
    val feedExit = rememberModuleListExitState(tabs[resolvedTab].modules, key = resolvedTab)
    val searchExit = rememberModuleListExitState(
        searchResults,
        key = state.searchQuery to resolvedTab,
    )
    val activeListHasContent = if (searching) searchExit.hasContent else feedExit.hasContent

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = rootContentWindowInsets(),
    ) { innerPadding ->
        when {
            state.isLoading -> KomiLoading(Modifier.padding(innerPadding))
            state.error != null ->
                KomiError(state.error!!, viewModel::refresh, Modifier.padding(innerPadding))
            state.recentlyUpdated.isEmpty() && !activeListHasContent -> KomiEmpty(
                message = stringResource(R.string.home_no_modules),
                modifier = Modifier.padding(innerPadding),
                actionLabel = stringResource(R.string.action_refresh),
                onAction = viewModel::refresh,
            )
            else -> KomiConstrainedContent(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                maxWidth = 1120.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(innerPadding)
                        .imePadding(),
                ) {
                    // The library shortcuts sit beside the search field rather than
                    // in a top bar: root tabs have none. An icon button's own 12dp
                    // inset stands in for the row's end padding.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KomiTextField(
                            value = state.searchQuery,
                            onValueChange = viewModel::onSearchQueryChange,
                            modifier = Modifier.weight(1f),
                            placeholder = stringResource(R.string.import_search_hint),
                            leadingIcon = Icons.Filled.Search,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            trailing = {
                                if (state.searchQuery.isNotEmpty()) {
                                    IconButton(onClick = viewModel::clearSearch) {
                                        Icon(
                                            Icons.Filled.Clear,
                                            contentDescription = stringResource(R.string.action_clear),
                                        )
                                    }
                                }
                            },
                        )
                        IconButton(onClick = onOpenPopular) {
                            Icon(
                                Icons.AutoMirrored.Filled.TrendingUp,
                                contentDescription = stringResource(R.string.popular_title),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onOpenFavourites) {
                            Icon(
                                Icons.Outlined.FavoriteBorder,
                                contentDescription = stringResource(R.string.library_favourites),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onOpenIgnoredModules) {
                            Icon(
                                Icons.Filled.Block,
                                contentDescription = stringResource(R.string.library_ignored_modules),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    KomiSegmented(
                        segments = tabs.map { KomiSegment(it.label) },
                        selectedIndex = resolvedTab,
                        onSelect = viewModel::selectTab,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )

                    // The refresh container starts below the segment row, so the
                    // indicator appears between the capsules and the list and only a
                    // pull on the list refreshes. Pulling on the header does not.
                    if (searching) {
                        if (!searchExit.hasContent) {
                            KomiEmpty(
                                message = stringResource(R.string.search_empty),
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            KomiText(
                                text = pluralStringResource(R.plurals.search_count, searchExit.items.size, searchExit.items.size),
                                role = KomiTextRole.Label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                maxLines = 1,
                            )
                            HomeModuleGrid(
                                exit = searchExit,
                                gridState = searchListState,
                                installedPackages = state.installedPackages,
                                isRefreshing = state.isRefreshing,
                                onRefresh = viewModel::refresh,
                                onOpenModule = onOpenModule,
                                onIgnoreModule = viewModel::ignoreModule,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )
                        }
                    } else {
                        HomeModuleGrid(
                            exit = feedExit,
                            gridState = listState,
                            installedPackages = state.installedPackages,
                            isRefreshing = state.isRefreshing,
                            onRefresh = viewModel::refresh,
                            onOpenModule = onOpenModule,
                            onIgnoreModule = viewModel::ignoreModule,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/** The refreshable module grid behind both the feed tabs and the search results. */
@Composable
private fun HomeModuleGrid(
    exit: ModuleListExitState<Module>,
    gridState: LazyStaggeredGridState,
    installedPackages: Set<String>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenModule: (String) -> Unit,
    onIgnoreModule: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
        ModuleListExit(exit, Modifier.fillMaxSize()) { displayed ->
            LazyVerticalStaggeredGrid(
                state = gridState,
                columns = StaggeredGridCells.Adaptive(minSize = 320.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = 32.dp,
                ),
                verticalItemSpacing = 10.dp,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(displayed, key = { it.packageName }) { module ->
                    ModuleCard(
                        module = module,
                        installed = module.packageName in installedPackages,
                        onOpen = { onOpenModule(module.packageName) },
                        onIgnore = { onIgnoreModule(module.packageName) },
                        modifier = Modifier.animateItem(
                            fadeInSpec = null,
                            placementSpec = tween(MODULE_ITEM_PLACEMENT_MILLIS, easing = FastOutSlowInEasing),
                            fadeOutSpec = tween(MODULE_ITEM_FADE_MILLIS, easing = FastOutSlowInEasing),
                        ),
                    )
                }
            }
        }
    }
}

private data class HomeTab(
    val label: String,
    val modules: List<Module>,
)

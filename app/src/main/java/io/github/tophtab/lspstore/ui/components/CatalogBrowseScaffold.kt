package io.github.tophtab.lspstore.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.ui.design.Block
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiEmpty
import io.github.tophtab.lspstore.ui.design.KomiError
import io.github.tophtab.lspstore.ui.design.KomiLoading
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSegmented
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.splitBottomInset
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.launch

@Composable
internal fun SearchBarRow(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KomiTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            placeholder = placeholder,
            leadingIcon = Icons.Filled.Search,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            trailing = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = onClear) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.action_clear))
                    }
                }
            },
        )
        actions()
    }
}

/**
 * Shared root-tab layout for Repository and Explore: search bar with Favourites
 * and Ignored shortcuts, two-shelf segmented control, and a pull-to-refresh
 * staggered grid of [ModuleCard]s.
 */
@Composable
internal fun CatalogBrowseScaffold(
    isLoading: Boolean,
    isRefreshing: Boolean,
    error: String?,
    searchQuery: String,
    selectedTabIndex: Int,
    feedExit: ModuleListExitState<Module>,
    searchExit: ModuleListExitState<Module>,
    feedGridState: LazyStaggeredGridState,
    searchGridState: LazyStaggeredGridState,
    emptyMessage: String,
    emptyActionLabel: String,
    onEmptyAction: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenFavourites: () -> Unit,
    onOpenIgnoredModules: () -> Unit,
    onOpenModule: (Module, Boolean) -> Unit,
    onIgnoreModule: (String) -> Unit,
    onUndoIgnoreModule: ((String) -> Unit)? = null,
    cardStatus: (Module, Boolean) -> ModuleCardStatus?,
    cardDimmed: (Module, Boolean) -> Boolean = { _, _ -> false },
    showHeaderWhenFeedEmpty: Boolean = false,
) {
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val ignoredLabel = stringResource(R.string.detail_module_ignored)
    val undoLabel = stringResource(R.string.action_undo)
    val handleIgnore: (String) -> Unit = { pkg ->
        onIgnoreModule(pkg)
        if (onUndoIgnoreModule != null) {
            coroutineScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val result =
                    snackbarHostState.showSnackbar(
                        message = ignoredLabel,
                        actionLabel = undoLabel,
                        duration = SnackbarDuration.Short,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    onUndoIgnoreModule(pkg)
                }
            }
        }
    }
    val searching = searchQuery.isNotBlank()
    val segments =
        listOf(
            KomiSegment(stringResource(R.string.home_section_recently_updated)),
            KomiSegment(stringResource(R.string.home_section_most_starred)),
        )
    val resolvedTab = selectedTabIndex.coerceIn(0, segments.lastIndex)

    KomiScaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        when {
            isLoading -> {
                KomiLoading(Modifier.padding(innerPadding))
            }

            error != null -> {
                KomiError(error, onRefresh, Modifier.padding(innerPadding))
            }

            !showHeaderWhenFeedEmpty && !searching && !feedExit.hasContent -> {
                KomiEmpty(
                    message = emptyMessage,
                    modifier = Modifier.padding(innerPadding),
                    actionLabel = emptyActionLabel,
                    onAction = onEmptyAction,
                )
            }

            else -> {
                KomiConstrainedContent(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(split.container),
                    maxWidth = 1120.dp,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .consumeWindowInsets(innerPadding),
                    ) {
                        SearchBarRow(
                            query = searchQuery,
                            placeholder = stringResource(R.string.import_search_hint),
                            onQueryChange = onSearchQueryChange,
                            onClear = onClearSearch,
                        ) {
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
                            segments = segments,
                            selectedIndex = resolvedTab,
                            onSelect = onSelectTab,
                            modifier =
                                Modifier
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
                                    modifier = Modifier.weight(1f).padding(bottom = split.bottom),
                                )
                            } else {
                                KomiText(
                                    text =
                                        pluralStringResource(
                                            R.plurals.search_count,
                                            searchExit.items.size,
                                            searchExit.items.size,
                                        ),
                                    role = KomiTextRole.Label,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                    maxLines = 1,
                                )
                                CatalogModuleGrid(
                                    exit = searchExit,
                                    gridState = searchGridState,
                                    gridKey = resolvedTab,
                                    isRefreshing = isRefreshing,
                                    onRefresh = onRefresh,
                                    onOpenModule = { module -> onOpenModule(module, true) },
                                    onIgnoreModule = handleIgnore,
                                    cardStatus = { module -> cardStatus(module, true) },
                                    cardDimmed = { module -> cardDimmed(module, true) },
                                    bottomInset = split.bottom,
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                )
                            }
                        } else if (!feedExit.hasContent) {
                            KomiEmpty(
                                message = emptyMessage,
                                modifier = Modifier.weight(1f).padding(bottom = split.bottom),
                                actionLabel = emptyActionLabel,
                                onAction = onEmptyAction,
                            )
                        } else {
                            CatalogModuleGrid(
                                exit = feedExit,
                                gridState = feedGridState,
                                gridKey = resolvedTab,
                                isRefreshing = isRefreshing,
                                onRefresh = onRefresh,
                                onOpenModule = { module -> onOpenModule(module, false) },
                                onIgnoreModule = handleIgnore,
                                cardStatus = { module -> cardStatus(module, false) },
                                cardDimmed = { module -> cardDimmed(module, false) },
                                bottomInset = split.bottom,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogModuleGrid(
    exit: ModuleListExitState<Module>,
    gridState: LazyStaggeredGridState,
    gridKey: Any,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenModule: (Module) -> Unit,
    onIgnoreModule: (String) -> Unit,
    cardStatus: (Module) -> ModuleCardStatus?,
    cardDimmed: (Module) -> Boolean,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
        ModuleListExit(exit, Modifier.fillMaxSize()) { displayed ->
            // Reset the staggered grid and its item animator on shelf switches only,
            // and clip before LazyStaggeredGrid attaches its animator node so
            // disappearing layers cannot paint over the header above.
            key(gridKey, gridState) {
                LazyVerticalStaggeredGrid(
                    state = gridState,
                    columns = StaggeredGridCells.Adaptive(minSize = 320.dp),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .clipToBounds(),
                    contentPadding =
                        PaddingValues(
                            start = 12.dp,
                            end = 12.dp,
                            bottom = 32.dp + bottomInset,
                        ),
                    verticalItemSpacing = 10.dp,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayed, key = { it.packageName }) { module ->
                        ModuleCard(
                            module = module,
                            status = cardStatus(module),
                            dimmed = cardDimmed(module),
                            onOpen = { onOpenModule(module) },
                            onIgnore = { onIgnoreModule(module.packageName) },
                            modifier =
                                Modifier.animateItem(
                                    fadeInSpec = null,
                                    placementSpec =
                                        tween(
                                            MODULE_ITEM_PLACEMENT_MILLIS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    fadeOutSpec =
                                        tween(
                                            MODULE_ITEM_FADE_MILLIS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                ),
                        )
                    }
                }
            }
        }
    }
}

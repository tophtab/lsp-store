package io.github.tophtab.lspstore.ui.screens.author

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.appViewModel
import io.github.tophtab.lspstore.ui.components.MODULE_ITEM_FADE_MILLIS
import io.github.tophtab.lspstore.ui.components.MODULE_ITEM_PLACEMENT_MILLIS
import io.github.tophtab.lspstore.ui.components.ModuleCard
import io.github.tophtab.lspstore.ui.components.ModuleCardStatus
import io.github.tophtab.lspstore.ui.components.ModuleListExit
import io.github.tophtab.lspstore.ui.components.rememberModuleListExitState
import io.github.tophtab.lspstore.ui.design.KomiAdaptiveGridContainer
import io.github.tophtab.lspstore.ui.design.KomiEmpty
import io.github.tophtab.lspstore.ui.design.KomiError
import io.github.tophtab.lspstore.ui.design.KomiLoading
import io.github.tophtab.lspstore.ui.design.KomiSectionHeader
import io.github.tophtab.lspstore.ui.design.KomiSubScreenScaffold
import io.github.tophtab.lspstore.ui.design.splitBottomInset

@Composable
fun AuthorScreen(
    author: String,
    onBack: () -> Unit,
    onOpenModule: (String) -> Unit,
) {
    val viewModel = appViewModel(key = "author-$author") { AuthorViewModel(it, author) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyStaggeredGridState()
    val listExit = rememberModuleListExitState(state.modules, key = author)

    KomiSubScreenScaffold(
        title = state.author,
        onBack = onBack,
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        when {
            state.isLoading -> {
                KomiLoading(Modifier.padding(innerPadding))
            }

            state.error != null -> {
                KomiError(state.error!!, viewModel::refresh, Modifier.padding(innerPadding))
            }

            state.modules.isEmpty() && !listExit.hasContent -> {
                KomiEmpty(stringResource(R.string.author_no_modules), Modifier.padding(innerPadding))
            }

            else -> {
                ModuleListExit(listExit, Modifier.fillMaxSize().padding(split.container)) { displayed ->
                    KomiAdaptiveGridContainer(
                        bottomInset = split.bottom,
                        modifier = Modifier.fillMaxSize(),
                        gridModifier = Modifier.clipToBounds(),
                        state = listState,
                    ) {
                        item(key = "author-count", span = StaggeredGridItemSpan.FullLine) {
                            KomiSectionHeader(
                                title = pluralStringResource(R.plurals.author_module_count, displayed.size, displayed.size),
                            )
                        }
                        items(displayed, key = { it.packageName }) { module ->
                            ModuleCard(
                                module = module,
                                status =
                                    if (module.packageName in state.installedPackages) {
                                        ModuleCardStatus.INSTALLED
                                    } else {
                                        null
                                    },
                                onOpen = { onOpenModule(module.packageName) },
                                onIgnore = { viewModel.ignoreModule(module.packageName) },
                                modifier =
                                    Modifier.animateItem(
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
    }
}

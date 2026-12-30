package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R

/**
 * Shared screen scaffold defaulting to [WindowInsets.safeDrawing] so display cutouts
 * and gesture bars are respected on every screen.
 */
@Composable
fun KomiScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    containerColor: Color = MaterialTheme.colorScheme.background,
    contentColor: Color = contentColorFor(containerColor),
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = topBar,
        bottomBar = bottomBar,
        snackbarHost = snackbarHost,
        floatingActionButton = floatingActionButton,
        floatingActionButtonPosition = floatingActionButtonPosition,
        containerColor = containerColor,
        contentColor = contentColor,
        contentWindowInsets = contentWindowInsets,
        content = content,
    )
}

/** Back-navigable sub-screen scaffold wrapping [KomiScaffold] and [KomiTopBar]. */
@Composable
fun KomiSubScreenScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    KomiScaffold(
        modifier = modifier,
        topBar = {
            KomiTopBar(
                title = title,
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
                actions = actions,
            )
        },
        content = content,
    )
}

/** Scrollable constrained sub-screen with standard insets, padding and item spacing. */
@Composable
fun KomiScrollableSubScreen(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    KomiSubScreenScaffold(
        title = title,
        onBack = onBack,
        modifier = modifier,
        actions = actions,
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(split.container)) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp, bottom = 28.dp + split.bottom),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** Adaptive 320.dp staggered grid centered within the 1120.dp wide-screen constraint. */
@Composable
fun KomiAdaptiveGridContainer(
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    gridModifier: Modifier = Modifier,
    state: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    content: LazyStaggeredGridScope.() -> Unit,
) {
    KomiConstrainedContent(
        modifier = modifier,
        maxWidth = 1120.dp,
    ) {
        LazyVerticalStaggeredGrid(
            state = state,
            columns = StaggeredGridCells.Adaptive(minSize = 320.dp),
            modifier = gridModifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp + bottomInset),
            verticalItemSpacing = 10.dp,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

/**
 * Splits [Scaffold] inner padding into [container] (top + horizontal, zero bottom)
 * for outer layout wrappers and [bottom] for scrollable `contentPadding`, letting
 * scrollable content draw behind the transparent gesture bar while remaining reachable.
 */
@Immutable
data class KomiSplitPadding(
    val container: PaddingValues,
    val bottom: Dp,
)

@Composable
fun PaddingValues.splitBottomInset(): KomiSplitPadding {
    val layoutDirection = LocalLayoutDirection.current
    return KomiSplitPadding(
        container =
            PaddingValues(
                start = calculateStartPadding(layoutDirection),
                top = calculateTopPadding(),
                end = calculateEndPadding(layoutDirection),
                bottom = 0.dp,
            ),
        bottom = calculateBottomPadding(),
    )
}

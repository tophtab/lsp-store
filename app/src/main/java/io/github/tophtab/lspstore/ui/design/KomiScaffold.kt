package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
        container = PaddingValues(
            start = calculateStartPadding(layoutDirection),
            top = calculateTopPadding(),
            end = calculateEndPadding(layoutDirection),
            bottom = 0.dp,
        ),
        bottom = calculateBottomPadding(),
    )
}

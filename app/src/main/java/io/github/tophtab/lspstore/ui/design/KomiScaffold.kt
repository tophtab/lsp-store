package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Standard Material 3 scaffold configured with [WindowInsets.safeDrawing] by
 * default so top bars, FABs, snackbars, and content stay clear of display
 * cutouts and system bars on edge-to-edge Android 15+ displays.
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
 * Splits a [KomiScaffold] `innerPadding` into:
 * - [containerPadding]: top and horizontal insets for outer containers so top
 *   bars, headers, and pull-to-refresh indicators stay clear of cutouts and
 *   bars without clipping scrollable content above the gesture bar.
 * - [bottomPadding]: bottom inset forwarded into scrollable `contentPadding`
 *   (and any overlay FABs not hosted by `KomiScaffold.floatingActionButton`).
 */
@Immutable
data class KomiScaffoldPadding(
    val containerPadding: PaddingValues,
    val bottomPadding: Dp,
) {
    fun scrollContentPadding(
        start: Dp = 0.dp,
        top: Dp = 0.dp,
        end: Dp = 0.dp,
        bottom: Dp = 0.dp,
    ): PaddingValues = PaddingValues(
        start = start,
        top = top,
        end = end,
        bottom = bottom + bottomPadding,
    )
}

fun PaddingValues.splitScaffoldPadding(): KomiScaffoldPadding = KomiScaffoldPadding(
    containerPadding = WithoutBottomPaddingValues(this),
    bottomPadding = calculateBottomPadding(),
)

private class WithoutBottomPaddingValues(
    private val delegate: PaddingValues,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        delegate.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = delegate.calculateTopPadding()

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        delegate.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp = 0.dp

    override fun equals(other: Any?): Boolean =
        other is WithoutBottomPaddingValues && delegate == other.delegate

    override fun hashCode(): Int = delegate.hashCode()
}

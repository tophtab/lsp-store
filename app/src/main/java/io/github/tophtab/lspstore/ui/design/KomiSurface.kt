package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Primary card container: 16dp corner, crisp tonal surface and a whisper-thin
 * hairline border so cards lift cleanly off the neutral background without
 * visual clutter or heavy drop shadows.
 */
@Composable
fun KomiSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    elevation: Dp = 0.dp,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable () -> Unit,
) {
    val border = BorderStroke(0.5.dp, borderColor)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = MaterialTheme.shapes.medium,
            color = color,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            shadowElevation = elevation,
        ) {
            Box(modifier = Modifier.padding(contentPadding)) { content() }
        }
    } else {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.medium,
            color = color,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            shadowElevation = elevation,
        ) {
            Box(modifier = Modifier.padding(contentPadding)) { content() }
        }
    }
}

@Composable
fun KomiDivider(
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    thickness: Dp = Dp.Unspecified,
) {
    HorizontalDivider(
        modifier = modifier,
        color = if (color != Color.Unspecified) color
        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f),
        thickness = if (thickness != Dp.Unspecified) thickness else 0.75.dp,
    )
}

package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.ui.components.rememberRelativeTime
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalKomiType

@Composable
internal fun SectionHeading(
    title: String,
    modifier: Modifier = Modifier,
) {
    KomiText(
        text = title,
        role = KomiTextRole.TitleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier.fillMaxWidth().semantics { heading() },
    )
}

/** Install log block: a mono list of the download / install steps. */
@Composable
internal fun InstallLogCard(lines: List<String>) {
    KomiSurface(contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            lines.forEach { line ->
                KomiText(
                    text = "\u2022 $line",
                    role = KomiTextRole.Mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun WhatsNewCard(
    release: Release,
    notes: String,
    richBlocks: List<ReadmeBlock>? = null,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onImageClick: ((String) -> Unit)? = null,
) {
    val cardColor = MaterialTheme.colorScheme.surfaceContainerLow
    val bodyStyle = LocalKomiType.current.styleFor(KomiTextRole.Body, MaterialTheme.typography)
    var overflows by remember(release.tagName, notes, richBlocks) { mutableStateOf(false) }

    KomiSurface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        color = cardColor,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KomiText(
                    text = release.version?.versionName ?: release.tagName,
                    role = KomiTextRole.TitleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                KomiText(
                    text = rememberRelativeTime(release.publishedAt),
                    role = KomiTextRole.Label,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            KomiDivider(modifier = Modifier.padding(vertical = 10.dp))
            Box {
                CollapsibleOverflowBox(
                    expanded = expanded,
                    maxCollapsedHeight = 180.dp,
                    onOverflowChanged = { if (overflows != it) overflows = it },
                ) {
                    if (!richBlocks.isNullOrEmpty()) {
                        WhatsNewBlocks(richBlocks, bodyStyle, onImageClick)
                    } else {
                        KomiText(
                            text = notes,
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (!expanded && overflows) {
                    Box(
                        modifier =
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.45f to cardColor.copy(alpha = 0f),
                                        0.80f to cardColor.copy(alpha = 0.65f),
                                        1.0f to cardColor,
                                    ),
                                ),
                    )
                }
            }
            if (overflows) {
                Spacer(Modifier.height(10.dp))
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    KomiButton(
                        onClick = onToggleExpanded,
                        label = stringResource(if (expanded) R.string.show_less else R.string.read_more),
                        variant = KomiButtonVariant.Tonal,
                        size = KomiButtonSize.Small,
                    )
                }
            }
        }
    }
}

@Composable
private fun WhatsNewBlocks(
    blocks: List<ReadmeBlock>,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is ReadmeBlock.Details -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        block.blocks.forEach { ReadmeBlockView(it, bodyStyle, onImageClick) }
                    }
                }

                is ReadmeBlock.Table -> {
                    val rows = listOfNotNull(block.header) + block.rows
                    Column {
                        rows.forEachIndexed { index, row ->
                            ReadmeTableRowPanel(
                                ReadmeLazyItem.TableRow(
                                    row = row,
                                    first = index == 0,
                                    last = index == rows.lastIndex,
                                    key = "",
                                    depth = 0,
                                ),
                                onImageClick = onImageClick,
                            )
                        }
                    }
                }

                else -> {
                    ReadmeBlockView(block, bodyStyle, onImageClick)
                }
            }
        }
    }
}

/**
 * Measures content at its natural height and caps it to [maxCollapsedHeight]
 * only when it genuinely overflows, avoiding both awkward empty space on short
 * Chinese notes and missed collapses on dense bullet lists.
 */
@Composable
private fun CollapsibleOverflowBox(
    expanded: Boolean,
    maxCollapsedHeight: Dp,
    onOverflowChanged: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    Layout(
        content = content,
        modifier = Modifier.fillMaxWidth().clipToBounds(),
    ) { measurables, constraints ->
        val maxCollapsedPx = maxCollapsedHeight.roundToPx()
        val placeable =
            measurables.firstOrNull()?.measure(
                constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
            )
        val fullHeight = placeable?.height ?: 0
        val overflows = fullHeight > maxCollapsedPx
        onOverflowChanged(overflows)
        val layoutHeight = if (!expanded && overflows) maxCollapsedPx else fullHeight
        layout(constraints.maxWidth, layoutHeight) {
            placeable?.placeRelative(0, 0)
        }
    }
}

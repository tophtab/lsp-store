@file:OptIn(ExperimentalLayoutApi::class)

package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import io.github.tophtab.lspstore.ui.theme.LocalKomiType

/**
 * Parse on a worker and retain the page's result so lazy scroll restoration
 * never starts with an empty item count when returning to this screen.
 */
@Composable
internal fun rememberReadmeBlocks(html: String?, baseUrl: String?, document: ReadmeDocument): List<ReadmeBlock>? {
    val dark = LocalIsDarkTheme.current
    val accent = MaterialTheme.colorScheme.primary
    val inlineCode = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    val key = remember(html, baseUrl, dark, accent, inlineCode) {
        ReadmeDocumentKey(html.orEmpty(), baseUrl, dark, accent, inlineCode)
    }
    val parsed = remember(document, key) {
        mutableStateOf(
            if (key.html.isBlank()) emptyList() else document.cached(key) ?: document.previousContent(key),
        )
    }
    LaunchedEffect(document, key) {
        if (key.html.isNotBlank()) parsed.value = document.load(key)
    }
    return parsed.value
}

internal val ReadmeExpandedPathsSaver = listSaver<Set<String>, String>(
    save = { it.toList() }, restore = { it.toSet() },
)

@Composable
internal fun ReadmeLazyItemView(item: ReadmeLazyItem, bodyStyle: TextStyle, onToggle: (String) -> Unit, modifier: Modifier = Modifier) {
    val bottom = when (item) {
        is ReadmeLazyItem.TableRow -> if (item.last) 12.dp else 0.dp
        is ReadmeLazyItem.Details -> if (item.expanded) 8.dp else 12.dp
        else -> 12.dp
    }
    Box(modifier.padding(start = (item.depth.coerceAtMost(6) * 12).dp, bottom = bottom)) {
        when (item) {
            is ReadmeLazyItem.Block -> ReadmeBlockView(item.block, bodyStyle)
            is ReadmeLazyItem.Details -> ReadmeDetailsHeader(item.block, item.expanded) { onToggle(item.path) }
            is ReadmeLazyItem.TableRow -> ReadmeTableRowPanel(item)
        }
    }
}

@Composable
internal fun ReadmeBlockView(block: ReadmeBlock, bodyStyle: TextStyle) {
    GuardedReadmeLinks { ReadmeBlockBody(block, bodyStyle) }
}

@Composable
private fun GuardedReadmeLinks(content: @Composable () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val guarded = remember(uriHandler) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (
                    uri.startsWith("http://", ignoreCase = true) ||
                    uri.startsWith("https://", ignoreCase = true) ||
                    uri.startsWith("mailto:", ignoreCase = true)
                ) {
                    runCatching { uriHandler.openUri(uri) }
                }
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides guarded) {
        content()
    }
}

@Composable
private fun ReadmeBlockBody(block: ReadmeBlock, bodyStyle: TextStyle) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (block) {
        is ReadmeBlock.Text -> Text(
            text = block.annotated,
            style = bodyStyle,
            color = MaterialTheme.colorScheme.onSurface,
        )

        is ReadmeBlock.Heading -> Text(
            text = block.annotated,
            style = LocalKomiType.current.styleFor(KomiTextRole.Title).copy(
                fontWeight = FontWeight.Bold,
                fontSize = when (block.level) {
                    1 -> 24.sp
                    2 -> 22.sp
                    3 -> 20.sp
                    4 -> 18.sp
                    else -> 16.sp
                },
            ),
            color = MaterialTheme.colorScheme.onBackground,
        )

        is ReadmeBlock.Code -> KomiSurface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentPadding = PaddingValues(12.dp),
        ) {
            KomiText(
                text = block.text,
                role = KomiTextRole.Mono,
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        is ReadmeBlock.Bullet -> ReadmeListItem(
            marker = "\u2022",
            annotated = block.annotated,
            bodyStyle = bodyStyle,
            depth = block.depth,
        )

        is ReadmeBlock.Ordered -> ReadmeListItem(
            marker = "${block.number}.",
            annotated = block.annotated,
            bodyStyle = bodyStyle,
            depth = block.depth,
        )

        is ReadmeBlock.Quote -> {
            val barColor = MaterialTheme.colorScheme.primary
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawRect(color = barColor, size = Size(3.dp.toPx(), size.height))
                    }
                    .padding(start = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                block.blocks.forEach { child ->
                    when (child) {
                        is ReadmeBlock.Text -> Text(
                            text = child.annotated,
                            style = bodyStyle,
                            color = muted,
                        )
                        is ReadmeBlock.Table -> {
                            val rows = listOfNotNull(child.header) + child.rows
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
                                    )
                                }
                            }
                        }
                        is ReadmeBlock.Details -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                child.blocks.forEach { ReadmeBlockBody(it, bodyStyle) }
                            }
                        }
                        else -> ReadmeBlockBody(child, bodyStyle)
                    }
                }
            }
        }

        is ReadmeBlock.Image -> AsyncImage(
            model = block.url,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .heightIn(max = 320.dp)
                .widthIn(max = 480.dp)
                .clip(MaterialTheme.shapes.small),
        )

        is ReadmeBlock.Badges -> FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            block.urls.forEach { url ->
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(18.dp).widthIn(max = 200.dp),
                )
            }
        }

        // Container blocks become headers and rows in the page's lazy list.
        is ReadmeBlock.Table, is ReadmeBlock.Details -> Unit

        is ReadmeBlock.Divider -> KomiDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            thickness = 1.dp,
        )
    }
}

@Composable
internal fun ReadmeListItem(marker: String, annotated: AnnotatedString, bodyStyle: TextStyle, depth: Int = 0) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = (depth.coerceAtMost(6) * 12).dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = marker,
            style = bodyStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = annotated,
            style = bodyStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Adjacent lazy rows retain a single table panel's rounded ends. */
@Composable
private fun ReadmeTableRowPanel(item: ReadmeLazyItem.TableRow) {
    val corner = androidx.compose.foundation.shape.CornerSize(0.dp)
    val shape = MaterialTheme.shapes.small.let {
        it.copy(
            topStart = if (item.first) it.topStart else corner,
            topEnd = if (item.first) it.topEnd else corner,
            bottomStart = if (item.last) it.bottomStart else corner,
            bottomEnd = if (item.last) it.bottomEnd else corner,
        )
    }
    Box(Modifier.fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outline, shape)
        .background(if (item.row.isHeader) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)) {
        GuardedReadmeLinks { ReadmeTableRowView(item.row) }
    }
}

@Composable
internal fun ReadmeTableRowView(row: ReadmeTableRow) {
    Row(modifier = Modifier.fillMaxWidth()) {
        row.cells.forEach { cell ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                val imageUrl = cell.imageUrl
                if (imageUrl != null) {
                    val caption = cell.captionText
                    AsyncImage(
                        model = imageUrl,
                        contentDescription = caption.ifBlank { null },
                        contentScale = ContentScale.Fit,
                        modifier = if (isBadgeUrl(imageUrl)) {
                            Modifier.height(18.dp).widthIn(max = 160.dp)
                        } else {
                            // Screenshot tables put several portrait images side
                            // by side; fit each one to its cell, not to 18 dp.
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp)
                        },
                    )
                    if (caption.isNotEmpty()) {
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                } else {
                    Text(
                        text = cell.annotated,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        fontWeight = if (row.isHeader) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (row.isHeader) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

/** GitHub `<details>` block: collapsed by default, like komi's expandable fence. */
@Composable
internal fun ReadmeDetailsHeader(block: ReadmeBlock.Details, expanded: Boolean, onToggle: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, outline, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            KomiText(
                text = block.title.ifBlank { stringResource(R.string.detail_readme_details) },
                role = KomiTextRole.Label,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

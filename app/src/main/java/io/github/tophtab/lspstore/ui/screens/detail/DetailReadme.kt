package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.design.ContentCopy
import io.github.tophtab.lspstore.ui.design.ExpandLess
import io.github.tophtab.lspstore.ui.design.ExpandMore
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.RadioButtonUnchecked
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import io.github.tophtab.lspstore.ui.theme.LocalKomiType
import io.github.tophtab.lspstore.ui.theme.LocalSemanticColors

/**
 * Parse on a worker and retain the page's result so lazy scroll restoration
 * never starts with an empty item count when returning to this screen.
 */
@Composable
internal fun rememberReadmeDocument(
    html: String?,
    baseUrl: String?,
    document: ReadmeDocument,
): ParsedReadmeDocument? {
    val dark = LocalIsDarkTheme.current
    val accent = MaterialTheme.colorScheme.primary
    val inlineCode = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f)
    val key =
        remember(html, baseUrl, dark, accent, inlineCode) {
            ReadmeDocumentKey(html.orEmpty(), baseUrl, dark, accent, inlineCode)
        }
    val parsed =
        remember(document, key) {
            mutableStateOf(
                if (key.html.isBlank()) {
                    ParsedReadmeDocument(documentId = "", blocks = emptyList())
                } else {
                    document.cached(key) ?: document.previousContent(key)
                },
            )
        }
    LaunchedEffect(document, key) {
        if (key.html.isNotBlank()) parsed.value = document.load(key)
    }
    return parsed.value
}

@Composable
internal fun rememberReleaseNotes(
    html: String?,
    baseUrl: String?,
    document: ReleaseNotesDocument,
): ParsedReleaseNotes? {
    val dark = LocalIsDarkTheme.current
    val accent = MaterialTheme.colorScheme.primary
    val inlineCode = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f)
    val key =
        remember(html, baseUrl, dark, accent, inlineCode) {
            ReadmeDocumentKey(html.orEmpty(), baseUrl, dark, accent, inlineCode)
        }
    val parsed =
        remember(document, key) {
            mutableStateOf(
                if (key.html.isBlank()) {
                    ParsedReleaseNotes(plainText = null, richBlocks = null)
                } else {
                    document.cached(key) ?: document.previousContent(key)
                },
            )
        }
    LaunchedEffect(document, key) {
        if (key.html.isNotBlank()) parsed.value = document.load(key)
    }
    return parsed.value
}

internal val ReadmeExpandedPathsSaver =
    listSaver<Set<String>, String>(
        save = { it.toList() },
        restore = { it.toSet() },
    )

/**
 * Renders one README item as a seamless slice of a single continuous KomiSurface
 * document card, keeping LazyColumn virtualization while framing the document
 * consistently on light, dark, AMOLED, and starry glass themes.
 */
@Composable
internal fun ReadmeLazyItemView(
    item: ReadmeLazyItem,
    bodyStyle: TextStyle,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    isLast: Boolean = false,
    tableScrollState: ScrollState? = null,
    onImageClick: ((String) -> Unit)? = null,
) {
    val heading = (item as? ReadmeLazyItem.Block)?.block as? ReadmeBlock.Heading
    val top =
        when {
            heading == null || isFirst -> 0.dp
            heading.level <= 2 -> 12.dp
            heading.level == 3 -> 10.dp
            else -> 6.dp
        }
    val bottom =
        when {
            isLast -> 0.dp
            item is ReadmeLazyItem.TableRow -> if (item.last) 12.dp else 0.dp
            item is ReadmeLazyItem.Details -> if (item.expanded) 8.dp else 12.dp
            heading != null -> 8.dp
            else -> 12.dp
        }
    val colors = MaterialTheme.colorScheme
    val cardColor = colors.surfaceContainerLow
    val borderColor = colors.outlineVariant.copy(alpha = 0.7f)
    val guideColor = colors.outlineVariant
    val cornerRadius = 16.dp
    val zeroCorner = CornerSize(0.dp)
    val mediumShape = MaterialTheme.shapes.medium
    val shape =
        mediumShape.copy(
            topStart = if (isFirst) mediumShape.topStart else zeroCorner,
            topEnd = if (isFirst) mediumShape.topEnd else zeroCorner,
            bottomStart = if (isLast) mediumShape.bottomStart else zeroCorner,
            bottomEnd = if (isLast) mediumShape.bottomEnd else zeroCorner,
        )

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(cardColor)
                .drawCardSliceBorder(isFirst, isLast, cornerRadius, borderColor)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = if (isFirst) 16.dp else 0.dp,
                    bottom = if (isLast) 16.dp else 0.dp,
                ),
    ) {
        val indent = (item.depth.coerceAtMost(6) * 12).dp
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (item.depth > 0) {
                            Modifier
                                .drawBehind {
                                    val x = (indent.toPx() - 8.dp.toPx()).coerceAtLeast(1.dp.toPx())
                                    drawRect(
                                        color = guideColor,
                                        topLeft = Offset(x, 0f),
                                        size = Size(2.dp.toPx(), size.height),
                                    )
                                }.padding(start = indent)
                        } else {
                            Modifier
                        },
                    ).padding(top = top, bottom = bottom),
        ) {
            when (item) {
                is ReadmeLazyItem.Block -> ReadmeBlockView(item.block, bodyStyle, onImageClick)
                is ReadmeLazyItem.Details -> ReadmeDetailsHeader(item.block, item.expanded) { onToggle(item.path) }
                is ReadmeLazyItem.TableRow -> ReadmeTableRowPanel(item, tableScrollState, onImageClick)
                is ReadmeLazyItem.Gallery -> ReadmeGalleryView(item.images, onImageClick)
            }
        }
    }
}

private fun Modifier.drawCardSliceBorder(
    isFirst: Boolean,
    isLast: Boolean,
    cornerRadius: androidx.compose.ui.unit.Dp,
    color: Color,
): Modifier =
    drawBehind {
        val strokePx = 0.5.dp.toPx()
        val half = strokePx / 2f
        val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = strokePx)
        when {
            isFirst && isLast -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(half, half),
                    size = Size(w - strokePx, h - strokePx),
                    cornerRadius =
                        androidx.compose.ui.geometry
                            .CornerRadius(r, r),
                    style = stroke,
                )
            }

            isFirst -> {
                val path =
                    Path().apply {
                        moveTo(half, h)
                        lineTo(half, r)
                        arcTo(Rect(half, half, 2 * r - half, 2 * r - half), 180f, 90f, false)
                        lineTo(w - r, half)
                        arcTo(Rect(w - 2 * r + half, half, w - half, 2 * r - half), 270f, 90f, false)
                        lineTo(w - half, h)
                    }
                drawPath(path, color = color, style = stroke)
            }

            isLast -> {
                val path =
                    Path().apply {
                        moveTo(half, 0f)
                        lineTo(half, h - r)
                        arcTo(Rect(half, h - 2 * r + half, 2 * r - half, h - half), 180f, -90f, false)
                        lineTo(w - r, h - half)
                        arcTo(Rect(w - 2 * r + half, h - 2 * r + half, w - half, h - half), 90f, -90f, false)
                        lineTo(w - half, 0f)
                    }
                drawPath(path, color = color, style = stroke)
            }

            else -> {
                drawLine(color, Offset(half, 0f), Offset(half, h), strokeWidth = strokePx)
                drawLine(color, Offset(w - half, 0f), Offset(w - half, h), strokeWidth = strokePx)
            }
        }
    }

private const val MAX_INLINE_DETAILS_DEPTH = 16

@Composable
internal fun ReadmeInlineBlocks(
    blocks: List<ReadmeBlock>,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp = 8.dp,
    textColor: Color? = null,
) {
    GuardedReadmeLinks {
        ReadmeInlineBlocksContent(
            blocks = blocks,
            bodyStyle = bodyStyle,
            onImageClick = onImageClick,
            modifier = modifier,
            verticalSpacing = verticalSpacing,
            textColor = textColor,
            depth = 0,
        )
    }
}

@Composable
private fun ReadmeInlineBlocksContent(
    blocks: List<ReadmeBlock>,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    verticalSpacing: Dp,
    textColor: Color?,
    depth: Int,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        blocks.forEach { block ->
            when (block) {
                is ReadmeBlock.Text -> {
                    if (textColor != null) {
                        Text(
                            text = block.annotated,
                            style = bodyStyle,
                            color = textColor,
                            textAlign = if (block.centered) TextAlign.Center else TextAlign.Start,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        ReadmeBlockBody(block, bodyStyle, onImageClick)
                    }
                }

                is ReadmeBlock.Table -> {
                    val gallery = block.toGalleryImages()
                    if (gallery != null) {
                        ReadmeGalleryView(gallery, onImageClick)
                    } else {
                        val rows = listOfNotNull(block.header) + block.rows
                        if (rows.isNotEmpty()) {
                            val scrollState = rememberScrollState()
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
                                        tableScrollState = scrollState,
                                        onImageClick = onImageClick,
                                    )
                                }
                            }
                        }
                    }
                }

                is ReadmeBlock.Details -> {
                    if (block.blocks.isNotEmpty() && depth < MAX_INLINE_DETAILS_DEPTH) {
                        ReadmeInlineBlocksContent(
                            blocks = block.blocks,
                            bodyStyle = bodyStyle,
                            onImageClick = onImageClick,
                            verticalSpacing = verticalSpacing,
                            textColor = textColor,
                            depth = depth + 1,
                        )
                    }
                }

                else -> {
                    ReadmeBlockBody(block, bodyStyle, onImageClick)
                }
            }
        }
    }
}

@Composable
internal fun ReadmeBlockView(
    block: ReadmeBlock,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)? = null,
) {
    GuardedReadmeLinks { ReadmeBlockBody(block, bodyStyle, onImageClick) }
}

@Composable
private fun GuardedReadmeLinks(content: @Composable () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val guarded =
        remember(uriHandler) {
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
private fun ReadmeBlockBody(
    block: ReadmeBlock,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)?,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val uriHandler = LocalUriHandler.current
    when (block) {
        is ReadmeBlock.Text -> {
            Text(
                text = block.annotated,
                style = bodyStyle,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = if (block.centered) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        is ReadmeBlock.Heading -> {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = block.annotated,
                    style =
                        LocalKomiType.current.styleFor(KomiTextRole.Title).copy(
                            fontWeight = FontWeight.Bold,
                            fontSize =
                                when (block.level) {
                                    1 -> 21.sp
                                    2 -> 18.5.sp
                                    3 -> 16.5.sp
                                    4 -> 15.sp
                                    else -> 14.sp
                                },
                            lineHeight =
                                when (block.level) {
                                    1 -> 27.sp
                                    2 -> 24.sp
                                    else -> 22.sp
                                },
                        ),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = if (block.centered) TextAlign.Center else TextAlign.Start,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (block.level <= 2 && !block.centered) {
                    KomiDivider(
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        thickness = 0.5.dp,
                    )
                }
            }
        }

        is ReadmeBlock.Code -> {
            val context = LocalContext.current
            KomiSurface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentPadding = PaddingValues(0.dp),
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(start = 12.dp, top = 12.dp, end = 38.dp, bottom = 12.dp),
                    ) {
                        KomiText(
                            text = block.text,
                            role = KomiTextRole.Mono,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(
                        onClick = { copyToClipboard(context, "code", block.text) },
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.diagnostics_copy),
                            tint = muted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }

        is ReadmeBlock.Bullet -> {
            if (block.checked != null) {
                ReadmeTaskItem(
                    checked = block.checked,
                    annotated = block.annotated,
                    bodyStyle = bodyStyle,
                    depth = block.depth,
                )
            } else {
                ReadmeListItem(
                    marker = "\u2022",
                    annotated = block.annotated,
                    bodyStyle = bodyStyle,
                    depth = block.depth,
                )
            }
        }

        is ReadmeBlock.Ordered -> {
            ReadmeListItem(
                marker = "${block.number}.",
                annotated = block.annotated,
                bodyStyle = bodyStyle,
                depth = block.depth,
            )
        }

        is ReadmeBlock.Alert -> {
            ReadmeAlertCard(block, bodyStyle, onImageClick)
        }

        is ReadmeBlock.Quote -> {
            val barColor = MaterialTheme.colorScheme.primary
            ReadmeInlineBlocks(
                blocks = block.blocks,
                bodyStyle = bodyStyle,
                onImageClick = onImageClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawRect(color = barColor, size = Size(3.dp.toPx(), size.height))
                        }.padding(start = 13.dp),
                verticalSpacing = 8.dp,
                textColor = muted,
            )
        }

        is ReadmeBlock.Image -> {
            val externalLink = isExternalImageLink(block.url, block.linkUrl)
            val fallbackDescription = stringResource(R.string.a11y_readme_image)
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (block.centered) Alignment.Center else Alignment.CenterStart,
            ) {
                ReadmeContentImage(
                    url = block.url,
                    contentDescription = block.alt.ifBlank { fallbackDescription },
                    onClick =
                        when {
                            externalLink -> ({ uriHandler.openUri(block.linkUrl!!) })
                            onImageClick != null -> ({ onImageClick(block.url) })
                            else -> null
                        },
                )
            }
        }

        is ReadmeBlock.Badges -> {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.spacedBy(
                        6.dp,
                        if (block.centered) Alignment.CenterHorizontally else Alignment.Start,
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val fallbackBadge = stringResource(R.string.a11y_readme_badge)
                block.badges.forEach { badge ->
                    ReadmeBadgeImage(
                        url = badge.imageUrl,
                        contentDescription = badge.alt.ifBlank { fallbackBadge },
                        onClick = badge.linkUrl?.let { link -> { uriHandler.openUri(link) } },
                    )
                }
            }
        }

        // Container blocks become headers and rows in the page's lazy list.
        is ReadmeBlock.Table, is ReadmeBlock.Details -> {}

        is ReadmeBlock.Divider -> {
            KomiDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                thickness = 0.75.dp,
            )
        }
    }
}

@Composable
private fun ReadmeAlertCard(
    alert: ReadmeBlock.Alert,
    bodyStyle: TextStyle,
    onImageClick: ((String) -> Unit)?,
) {
    val semantic = LocalSemanticColors.current
    val role =
        when (alert.kind) {
            ReadmeAlertKind.NOTE -> semantic.info
            ReadmeAlertKind.TIP -> semantic.positive
            ReadmeAlertKind.IMPORTANT -> semantic.important
            ReadmeAlertKind.WARNING -> semantic.warning
            ReadmeAlertKind.CAUTION -> semantic.danger
        }
    val shape = MaterialTheme.shapes.small

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(role.container)
                .border(0.5.dp, role.border, shape)
                .drawBehind {
                    drawRect(color = role.accent, size = Size(3.dp.toPx(), size.height))
                }.padding(start = 13.dp, top = 10.dp, end = 12.dp, bottom = 10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            KomiText(
                text = alert.title,
                role = KomiTextRole.Label,
                fontWeight = FontWeight.Bold,
                color = role.onContainer,
            )
            if (alert.blocks.isNotEmpty()) {
                ReadmeInlineBlocks(
                    blocks = alert.blocks,
                    bodyStyle = bodyStyle,
                    onImageClick = onImageClick,
                    verticalSpacing = 6.dp,
                )
            }
        }
    }
}

@Composable
private fun ReadmeTaskItem(
    checked: Boolean,
    annotated: AnnotatedString,
    bodyStyle: TextStyle,
    depth: Int = 0,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = (depth.coerceAtMost(6) * 12).dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (checked) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 3.dp).size(16.dp),
        )
        Text(
            text = annotated,
            style = bodyStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ReadmeContentImage(
    url: String,
    contentDescription: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var state by remember(url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
    if (state is AsyncImagePainter.State.Error) return
    val loading = state is AsyncImagePainter.State.Loading || state is AsyncImagePainter.State.Empty
    Box(
        modifier =
            modifier
                .clip(MaterialTheme.shapes.small)
                .then(
                    if (loading) {
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    } else {
                        Modifier
                    },
                ).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = url,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            onState = { state = it },
            modifier =
                Modifier
                    .heightIn(max = 320.dp)
                    .widthIn(max = 480.dp),
        )
    }
}

@Composable
private fun ReadmeBadgeImage(
    url: String,
    contentDescription: String,
    onClick: (() -> Unit)?,
) {
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) return
    AsyncImage(
        model = url,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        onError = { failed = true },
        modifier =
            Modifier
                .height(20.dp)
                .widthIn(max = 200.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    )
}

/** Frameless horizontal screenshot gallery for pure-image Markdown tables. */
@Composable
internal fun ReadmeGalleryView(
    images: List<ReadmeGalleryImage>,
    onImageClick: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val fallbackScreenshot = stringResource(R.string.a11y_readme_screenshot)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        images.forEach { image ->
            var state by remember(image.url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
            if (state !is AsyncImagePainter.State.Error) {
                val loading = state is AsyncImagePainter.State.Loading || state is AsyncImagePainter.State.Empty
                val description = image.caption.ifBlank { image.alt }.ifBlank { fallbackScreenshot }
                Column(
                    modifier = Modifier.width(168.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .then(if (loading) Modifier.height(220.dp) else Modifier.heightIn(max = 300.dp))
                                .clip(MaterialTheme.shapes.small)
                                .background(colors.surfaceContainerHigh)
                                .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.7f), MaterialTheme.shapes.small)
                                .then(
                                    if (onImageClick !=
                                        null
                                    ) {
                                        Modifier.clickable(role = Role.Button) { onImageClick(image.url) }
                                    } else {
                                        Modifier
                                    },
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = image.url,
                            contentDescription = description,
                            contentScale = ContentScale.Fit,
                            onState = { state = it },
                            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                        )
                    }
                    if (image.caption.isNotEmpty()) {
                        KomiText(
                            text = image.caption,
                            role = KomiTextRole.LabelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 5.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReadmeListItem(
    marker: String,
    annotated: AnnotatedString,
    bodyStyle: TextStyle,
    depth: Int = 0,
) {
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

/** Adjacent lazy rows retain a single table panel's rounded ends without doubled borders. */
@Composable
internal fun ReadmeTableRowPanel(
    item: ReadmeLazyItem.TableRow,
    tableScrollState: ScrollState? = null,
    onImageClick: ((String) -> Unit)? = null,
) {
    val corner = CornerSize(0.dp)
    val shape =
        MaterialTheme.shapes.small.let {
            it.copy(
                topStart = if (item.first) it.topStart else corner,
                topEnd = if (item.first) it.topEnd else corner,
                bottomStart = if (item.last) it.bottomStart else corner,
                bottomEnd = if (item.last) it.bottomEnd else corner,
            )
        }
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (item.row.isHeader) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
            ).drawBehind {
                val stroke = 0.75.dp.toPx()
                val half = stroke / 2f
                drawLine(borderColor, Offset(half, 0f), Offset(half, size.height), stroke)
                drawLine(borderColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), stroke)
                if (item.first) {
                    drawLine(borderColor, Offset(0f, half), Offset(size.width, half), stroke)
                }
                drawLine(borderColor, Offset(0f, size.height - half), Offset(size.width, size.height - half), stroke)
            },
    ) {
        GuardedReadmeLinks { ReadmeTableRowView(item.row, tableScrollState, onImageClick) }
    }
}

@Composable
internal fun ReadmeTableRowView(
    row: ReadmeTableRow,
    tableScrollState: ScrollState? = null,
    onImageClick: ((String) -> Unit)? = null,
) {
    val scrollable = row.cells.size > 3 && tableScrollState != null
    val uriHandler = LocalUriHandler.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (scrollable) Modifier.horizontalScroll(tableScrollState) else Modifier),
    ) {
        row.cells.forEach { cell ->
            Column(
                modifier =
                    Modifier
                        .then(if (scrollable) Modifier.width(120.dp) else Modifier.weight(1f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                val imageUrl = cell.imageUrl
                if (imageUrl != null) {
                    val caption = cell.captionAnnotated
                    val badge = isBadgeUrl(imageUrl)
                    val externalLink = isExternalImageLink(imageUrl, cell.imageLinkUrl)
                    val imageClick: (() -> Unit)? =
                        when {
                            externalLink -> ({ uriHandler.openUri(cell.imageLinkUrl!!) })
                            !badge && onImageClick != null -> ({ onImageClick(imageUrl) })
                            else -> null
                        }
                    val fallback = stringResource(if (badge) R.string.a11y_readme_badge else R.string.a11y_readme_image)
                    AsyncImage(
                        model = imageUrl,
                        contentDescription = caption.text.ifBlank { cell.alt }.ifBlank { fallback },
                        contentScale = ContentScale.Fit,
                        modifier =
                            (
                                if (badge) {
                                    Modifier.height(18.dp).widthIn(max = 160.dp)
                                } else {
                                    Modifier.fillMaxWidth().heightIn(max = 320.dp)
                                }
                            ).clip(MaterialTheme.shapes.extraSmall)
                                .then(if (imageClick != null) Modifier.clickable(role = Role.Button, onClick = imageClick) else Modifier),
                    )
                    if (caption.text.isNotEmpty()) {
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            fontWeight = if (row.isHeader) FontWeight.SemiBold else FontWeight.Normal,
                            color =
                                if (row.isHeader) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                } else {
                    Text(
                        text = cell.annotated,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                        fontWeight = if (row.isHeader) FontWeight.SemiBold else FontWeight.Normal,
                        color =
                            if (row.isHeader) {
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
internal fun ReadmeDetailsHeader(
    block: ReadmeBlock.Details,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    val outline = MaterialTheme.colorScheme.outlineVariant
    val stateLabel =
        stringResource(
            if (expanded) R.string.a11y_state_expanded else R.string.a11y_state_collapsed,
        )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(0.75.dp, outline, shape),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggle)
                    .semantics { stateDescription = stateLabel }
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
                role = KomiTextRole.BodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Fullscreen pinch-to-zoom preview for README screenshots. */
@Composable
internal fun ReadmeImageLightbox(
    imageUrl: String,
    onDismiss: () -> Unit,
) {
    var scale by remember(imageUrl) { mutableFloatStateOf(1f) }
    var offset by remember(imageUrl) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .pointerInput(imageUrl) {
                        detectTapGestures(
                            onTap = { if (scale <= 1.05f) onDismiss() },
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.2f
                                }
                            },
                        )
                    }.pointerInput(imageUrl) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            offset =
                                if (nextScale <= 1.02f) {
                                    Offset.Zero
                                } else {
                                    val maxX = size.width * (nextScale - 1f) * 0.5f
                                    val maxY = size.height * (nextScale - 1f) * 0.5f
                                    Offset(
                                        (offset.x + pan.x).coerceIn(-maxX, maxX),
                                        (offset.y + pan.y).coerceIn(-maxY, maxY),
                                    )
                                }
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = stringResource(R.string.a11y_readme_image),
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
            )
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Top + WindowInsetsSides.End,
                            ),
                        ).padding(12.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.action_back),
                    tint = Color.White,
                )
            }
        }
    }
}

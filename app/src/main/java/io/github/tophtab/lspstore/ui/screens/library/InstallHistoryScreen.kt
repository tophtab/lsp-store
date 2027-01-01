package io.github.tophtab.lspstore.ui.screens.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.ui.appViewModel
import io.github.tophtab.lspstore.ui.components.PackageAvatar
import io.github.tophtab.lspstore.ui.components.formatRelativeTime
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiEmpty
import io.github.tophtab.lspstore.ui.design.KomiLoading
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.splitBottomInset
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant

internal data class VisibleHistorySlot(
    val id: String,
    val index: Int,
    val visualTop: Int,
    val size: Int,
)

internal data class PinnedHistoryTarget(
    val id: String,
    val index: Int,
)

internal data class PinnedHistoryHeader(
    val id: String,
    val index: Int,
    val translationY: Int,
)

internal fun computePinnedHeaderTranslationY(
    visualTop: Int,
    size: Int,
    headerHeightPx: Int,
): Int {
    val remaining = visualTop + size
    return if (headerHeightPx > 0 && remaining < headerHeightPx) {
        remaining.coerceAtLeast(0) - headerHeightPx
    } else {
        0
    }
}

internal fun resolvePinnedHistoryTarget(
    expandedIds: Set<String>,
    layoutInfoProvider: () -> LazyListLayoutInfo,
): PinnedHistoryTarget? {
    if (expandedIds.isEmpty()) return null
    val layoutInfo = layoutInfoProvider()
    val beforePadding = layoutInfo.beforeContentPadding
    for (item in layoutInfo.visibleItemsInfo) {
        val id = item.key as? String ?: continue
        if (id !in expandedIds) continue
        val visualTop = item.offset + beforePadding
        if (visualTop < 0 && visualTop + item.size > 0) {
            return PinnedHistoryTarget(id = id, index = item.index)
        }
    }
    return null
}

internal fun resolvePinnedHistoryTranslationY(
    targetId: String,
    layoutInfo: LazyListLayoutInfo,
    headerHeightPx: Int,
): Float {
    if (headerHeightPx <= 0) return 0f
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.key == targetId } ?: return 0f
    val visualTop = item.offset + layoutInfo.beforeContentPadding
    return computePinnedHeaderTranslationY(
        visualTop = visualTop,
        size = item.size,
        headerHeightPx = headerHeightPx,
    ).toFloat()
}

/**
 * Returns the single expanded item whose top header has scrolled above the
 * viewport while its changelog body is still on screen, along with the Y offset
 * that smoothly pushes the pinned bar off as the next item reaches the top.
 */
internal fun computePinnedHistoryHeader(
    visibleSlots: List<VisibleHistorySlot>,
    expandedIds: Set<String>,
    headerHeightPx: Int,
): PinnedHistoryHeader? {
    if (expandedIds.isEmpty()) return null
    val slot =
        visibleSlots.firstOrNull { slot ->
            slot.id in expandedIds &&
                slot.visualTop < 0 &&
                slot.visualTop + slot.size > 0
        } ?: return null
    return PinnedHistoryHeader(
        id = slot.id,
        index = slot.index,
        translationY = computePinnedHeaderTranslationY(slot.visualTop, slot.size, headerHeightPx),
    )
}

@Composable
fun InstallHistoryScreen(
    onBack: () -> Unit,
    onOpenModule: (String) -> Unit,
) {
    val viewModel = appViewModel(::InstallHistoryViewModel)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var clearConfirmOpen by remember { mutableStateOf(false) }

    val entriesById = remember(state.entries) { state.entries.associateBy { it.id } }

    // Once an expanded row scrolls completely out of view (e.g. down to the
    // next module), auto-collapse it so it never lingers or forces scrolling
    // back through an old changelog later.
    LaunchedEffect(listState) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val beforePadding = layoutInfo.beforeContentPadding
            layoutInfo.visibleItemsInfo
                .filter { item -> item.offset + beforePadding + item.size > 0 }
                .mapNotNull { it.key as? String }
                .toSet()
        }.distinctUntilChanged()
            .collect { visibleIds ->
                viewModel.collapseOffscreen(visibleIds)
            }
    }

    KomiScaffold(
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.history_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
                actions = {
                    if (state.entries.isNotEmpty()) {
                        KomiButton(
                            onClick = { clearConfirmOpen = true },
                            label = stringResource(R.string.action_clear),
                            variant = KomiButtonVariant.Text,
                            size = KomiButtonSize.Small,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        when {
            state.isLoading -> {
                KomiLoading(Modifier.padding(innerPadding))
            }

            state.entries.isEmpty() -> {
                KomiEmpty(
                    message = stringResource(R.string.history_empty),
                    modifier = Modifier.padding(innerPadding),
                )
            }

            else -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(split.container)
                            .clipToBounds(),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 32.dp + split.bottom),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.entries, key = { it.id }) { entry ->
                            val expanded = entry.id in state.expandedIds
                            HistoryRow(
                                entry = entry,
                                expanded = expanded,
                                changelog = state.changelogs[entry.id],
                                onOpenModule = { onOpenModule(entry.repoPackageName) },
                                onToggleExpand = { viewModel.toggleExpand(entry) },
                                onRetryChangelog = { viewModel.retryChangelog(entry) },
                            )
                        }
                    }

                    PinnedHistoryHeaderOverlay(
                        listState = listState,
                        expandedIds = state.expandedIds,
                        entriesById = entriesById,
                        onOpenModule = onOpenModule,
                        onCollapse = { entry, index ->
                            viewModel.toggleExpand(entry)
                            coroutineScope.launch {
                                listState.scrollToItem(index, 0)
                            }
                        },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }

    if (clearConfirmOpen) {
        KomiDialog(
            onDismissRequest = { clearConfirmOpen = false },
            title = stringResource(R.string.history_clear_title),
            confirmLabel = stringResource(R.string.action_clear),
            confirmVariant = KomiButtonVariant.Destructive,
            onConfirm = {
                clearConfirmOpen = false
                viewModel.clearAll()
            },
            dismissLabel = stringResource(R.string.action_cancel),
            onDismiss = { clearConfirmOpen = false },
        ) {
            KomiText(
                text = stringResource(R.string.history_clear_message),
                role = KomiTextRole.Body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PinnedHistoryHeaderOverlay(
    listState: LazyListState,
    expandedIds: Set<String>,
    entriesById: Map<String, InstallHistoryEntry>,
    onOpenModule: (String) -> Unit,
    onCollapse: (InstallHistoryEntry, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pinnedHeaderHeightPx by remember { mutableIntStateOf(0) }
    val pinnedTarget by remember(listState, expandedIds) {
        derivedStateOf {
            resolvePinnedHistoryTarget(expandedIds) { listState.layoutInfo }
        }
    }
    val target = pinnedTarget ?: return
    val pinnedEntry = entriesById[target.id] ?: return
    PinnedHistoryHeaderBar(
        entry = pinnedEntry,
        translationYProvider = {
            resolvePinnedHistoryTranslationY(
                targetId = target.id,
                layoutInfo = listState.layoutInfo,
                headerHeightPx = pinnedHeaderHeightPx,
            )
        },
        onMeasuredHeight = { pinnedHeaderHeightPx = it },
        onOpenModule = { onOpenModule(pinnedEntry.repoPackageName) },
        onCollapse = { onCollapse(pinnedEntry, target.index) },
        modifier = modifier,
    )
}

@Composable
private fun PinnedHistoryHeaderBar(
    entry: InstallHistoryEntry,
    translationYProvider: () -> Float,
    onMeasuredHeight: (Int) -> Unit,
    onOpenModule: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .graphicsLayer { this.translationY = translationYProvider() }
                .onSizeChanged { onMeasuredHeight(it.height) },
        shape =
            MaterialTheme.shapes.medium.copy(
                topStart = CornerSize(0.dp),
                topEnd = CornerSize(0.dp),
            ),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        HistoryHeaderRow(
            entry = entry,
            expanded = true,
            onOpenModule = onOpenModule,
            onToggleExpand = onCollapse,
        )
    }
}

@Composable
private fun HistoryRow(
    entry: InstallHistoryEntry,
    expanded: Boolean,
    changelog: HistoryChangelogState?,
    onOpenModule: () -> Unit,
    onToggleExpand: () -> Unit,
    onRetryChangelog: () -> Unit,
) {
    KomiSurface(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HistoryHeaderRow(
                entry = entry,
                expanded = expanded,
                onOpenModule = onOpenModule,
                onToggleExpand = onToggleExpand,
            )

            AnimatedVisibility(visible = expanded) {
                HistoryExpandedDetails(
                    entry = entry,
                    changelog = changelog,
                    onRetry = onRetryChangelog,
                )
            }
        }
    }
}

@Composable
private fun HistoryHeaderRow(
    entry: InstallHistoryEntry,
    expanded: Boolean,
    onOpenModule: () -> Unit,
    onToggleExpand: () -> Unit,
) {
    val versionText = historyVersionText(entry)
    val timeText =
        remember(entry.timestamp) {
            formatRelativeTime(Instant.ofEpochMilli(entry.timestamp))
        }
    val metaText = historyMetaText(entry, timeText)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onOpenModule)
                .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PackageAvatar(
            packageName = entry.packageName,
            label = entry.title,
            lastUpdateTime = entry.timestamp,
            size = 44,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            KomiText(
                text = entry.title,
                role = KomiTextRole.TitleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (versionText.isNotEmpty()) {
                KomiText(
                    text = versionText,
                    role = KomiTextRole.MonoSmall,
                    color =
                        if (entry.succeeded) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            KomiText(
                text = metaText,
                role = KomiTextRole.LabelSmall,
                color =
                    if (entry.succeeded) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        KomiButton(
            onClick = onToggleExpand,
            label = stringResource(if (expanded) R.string.history_collapse else R.string.history_details),
            variant = if (expanded) KomiButtonVariant.Tonal else KomiButtonVariant.Outline,
            size = KomiButtonSize.Small,
        )
    }
}

@Composable
private fun HistoryExpandedDetails(
    entry: InstallHistoryEntry,
    changelog: HistoryChangelogState?,
    onRetry: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        if (!entry.succeeded) {
            KomiText(
                text =
                    entry.errorMessage?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.error_install_failed),
                role = KomiTextRole.Body,
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
            )
            return
        }

        when (changelog) {
            null,
            HistoryChangelogState.Loading,
            -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }

            is HistoryChangelogState.Error -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    KomiText(
                        text = changelog.message,
                        role = KomiTextRole.Body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    KomiButton(
                        onClick = onRetry,
                        label = stringResource(R.string.action_retry),
                        variant = KomiButtonVariant.Outline,
                        size = KomiButtonSize.Small,
                    )
                }
            }

            is HistoryChangelogState.Loaded -> {
                if (changelog.releases.isEmpty()) {
                    KomiText(
                        text = stringResource(R.string.history_no_changelog),
                        role = KomiTextRole.Body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        changelog.releases.forEachIndexed { index, item ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                            }
                            ReleaseChangelogSection(item)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseChangelogSection(item: HistoryChangelogRelease) {
    val release = item.release
    val notesText = item.plainNotes
    val publishedText =
        remember(release.publishedAt) {
            formatRelativeTime(release.publishedAt)
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KomiText(
                text = release.version?.versionName ?: release.tagName,
                role = KomiTextRole.TitleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (publishedText.isNotEmpty()) {
                KomiText(
                    text = publishedText,
                    role = KomiTextRole.LabelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        KomiText(
            text = notesText ?: stringResource(R.string.history_no_changelog),
            role = KomiTextRole.Body,
            color =
                if (notesText != null) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun historyVersionText(entry: InstallHistoryEntry): String {
    val previous = entry.previousVersionName?.takeIf { it.isNotBlank() }
    val current =
        entry.versionName.takeIf { it.isNotBlank() }
            ?: entry.releaseTag?.substringAfter('-', "")?.takeIf { it.isNotBlank() }
            ?: ""
    return when {
        previous != null && current.isNotEmpty() && previous != current -> {
            stringResource(R.string.installed_version_arrow, previous, current)
        }

        current.isNotEmpty() -> {
            current
        }

        previous != null -> {
            previous
        }

        else -> {
            ""
        }
    }
}

@Composable
private fun historyMetaText(
    entry: InstallHistoryEntry,
    timeText: String,
): String {
    val actionLabel =
        when (entry.action) {
            InstallAction.INSTALL -> stringResource(R.string.history_action_install)
            InstallAction.UPDATE -> stringResource(R.string.history_action_update)
            InstallAction.REINSTALL -> stringResource(R.string.history_action_reinstall)
            InstallAction.DOWNGRADE -> stringResource(R.string.history_action_downgrade)
        }
    val parts = mutableListOf<String>()
    parts += actionLabel
    if (!entry.succeeded) {
        parts += stringResource(R.string.history_failed)
    }
    when (entry.source) {
        InstallSource.AUTO -> parts += stringResource(R.string.history_source_auto)
        InstallSource.BATCH -> parts += stringResource(R.string.history_source_batch)
        InstallSource.MANUAL -> Unit
    }
    if (timeText.isNotEmpty()) {
        parts += timeText
    }
    return parts.joinToString(" · ")
}

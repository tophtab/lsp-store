package io.github.tophtab.lspstore.ui.screens.detail

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.sanitizeHttpUrl
import io.github.tophtab.lspstore.ui.appViewModel
import io.github.tophtab.lspstore.ui.components.PullToRefreshBox
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.components.UninstallConfirmDialog
import io.github.tophtab.lspstore.ui.design.KomiError
import io.github.tophtab.lspstore.ui.design.KomiLoading
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.OpenInBrowser
import io.github.tophtab.lspstore.ui.design.Translate
import io.github.tophtab.lspstore.ui.design.splitBottomInset

@Composable
fun ModuleDetailScreen(
    packageName: String,
    onBack: () -> Unit,
    onOpenAuthor: (String) -> Unit,
) {
    val viewModel = appViewModel { ModuleDetailViewModel(it, packageName) }
    val state by viewModel.pageState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val shareTitle = stringResource(R.string.detail_share_module)
    var menuOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // komi's detail bar keeps the title empty while the hero is on screen, since
    // the module identity is in the hero. Once the hero scrolls away the bar
    // takes the name over, so the page never loses its context.
    val heroScrolledAway by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 }
    }
    val uninstallLabel = state.installed?.label ?: state.detail?.module?.title ?: packageName
    // A silent (root) uninstall would delete without any system prompt, so ask
    // here first; without root the system confirmation page is the prompt.
    var uninstallConfirm by remember { mutableStateOf(false) }

    fun requestUninstall() {
        if (state.rootInstall) {
            uninstallConfirm = true
        } else {
            viewModel.uninstall()
        }
    }
    val sourceUrl = remember(state.detail) { resolveSourceUrl(state.detail) }
    val sharePayload = remember(state.detail) { resolveSharePayload(state.detail) }
    val canTranslate = remember(state.detail) { canTranslateDetail(state.detail) }
    ToastMessageEffect(
        message = state.message,
        onConsumed = viewModel::clearMessage,
    )

    KomiScaffold(
        topBar = {
            // komi's detail bar keeps the title empty while the hero is visible;
            // the module identity lives in the hero below. A single action plus
            // the overflow menu mirrors KomiActionRow(maxVisible = 1).
            KomiTopBar(
                title =
                    if (heroScrolledAway) {
                        state.detail
                            ?.module
                            ?.title
                            .orEmpty()
                    } else {
                        ""
                    },
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
                scrolled = heroScrolledAway,
                actions = {
                    if (state.detail != null) {
                        val favouriteDescription =
                            stringResource(
                                if (state.isFavourite) {
                                    R.string.library_remove_favourite
                                } else {
                                    R.string.module_favourite
                                },
                            )
                        IconButton(onClick = viewModel::toggleFavourite) {
                            Icon(
                                imageVector =
                                    if (state.isFavourite) {
                                        Icons.Filled.Favorite
                                    } else {
                                        Icons.Outlined.FavoriteBorder
                                    },
                                contentDescription = favouriteDescription,
                                tint =
                                    if (state.isFavourite) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                            )
                        }
                    }
                    if (canTranslate) {
                        val translateDescription =
                            stringResource(
                                if (state.showTranslation) {
                                    R.string.detail_show_original
                                } else {
                                    R.string.detail_translate_page
                                },
                            )
                        IconToggleButton(
                            checked = state.showTranslation,
                            onCheckedChange = { viewModel.toggleTranslation() },
                            colors =
                                IconButtonDefaults.iconToggleButtonColors(
                                    containerColor = Color.Transparent,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            shape = MaterialTheme.shapes.small,
                        ) {
                            if (state.showTranslation && state.isTranslating) {
                                CircularProgressIndicator(
                                    modifier =
                                        Modifier
                                            .size(20.dp)
                                            .semantics { contentDescription = translateDescription },
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                Icon(
                                    Icons.Outlined.Translate,
                                    contentDescription = translateDescription,
                                )
                            }
                        }
                    }
                    if (sourceUrl != null) {
                        IconButton(onClick = {
                            sanitizeHttpUrl(sourceUrl)?.let { safeUrl ->
                                runCatching { uriHandler.openUri(safeUrl) }
                            }
                        }) {
                            Icon(
                                Icons.Filled.OpenInBrowser,
                                contentDescription = stringResource(R.string.detail_open_source),
                            )
                        }
                    }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.action_more),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        val detail = state.detail
        when {
            state.isLoading -> {
                KomiLoading(Modifier.padding(innerPadding))
            }

            state.error != null -> {
                KomiError(state.error!!, viewModel::load, Modifier.padding(innerPadding))
            }

            detail != null -> {
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = viewModel::load,
                    modifier = Modifier.fillMaxSize().padding(split.container),
                ) {
                    DetailContent(
                        readmeDocument = viewModel.readmeDocument,
                        releaseNotesDocument = viewModel.releaseNotesDocument,
                        state = state,
                        installProgress = viewModel.installProgress,
                        detail = detail,
                        listState = listState,
                        onInstallAsset = viewModel::installAsset,
                        onProbeAssets = viewModel::probeRelease,
                        onTranslateNotes = viewModel::translateNotes,
                        onOpenAuthor = onOpenAuthor,
                        onCancel = viewModel::cancelInstall,
                        onSelectChannel = viewModel::selectChannel,
                        onRunAiExplain = viewModel::runAiExplain,
                        onRunAiAnalyze = viewModel::runAiAnalyze,
                        bottomInset = split.bottom,
                    )
                }
            }
        }
    }

    if (menuOpen) {
        DetailActionsSheet(
            state = state,
            onDismiss = { menuOpen = false },
            onShare =
                sharePayload?.let { payload ->
                    {
                        val intent =
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                payload.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                                putExtra(Intent.EXTRA_TEXT, payload.url)
                            }
                        try {
                            context.startActivity(Intent.createChooser(intent, shareTitle))
                        } catch (_: ActivityNotFoundException) {
                            // No share target available on this device.
                        }
                    }
                },
            onSetModuleIgnored = viewModel::setModuleIgnored,
            onUninstall = ::requestUninstall,
        )
    }

    if (uninstallConfirm) {
        UninstallConfirmDialog(
            label = uninstallLabel,
            onConfirm = {
                uninstallConfirm = false
                viewModel.uninstall()
            },
            onDismiss = { uninstallConfirm = false },
        )
    }
}

internal data class ModuleSharePayload(
    val url: String,
    val subject: String?,
)

internal fun resolveSourceUrl(detail: ModuleDetail?): String? = sanitizeHttpUrl(detail?.sourceUrl) ?: sanitizeHttpUrl(detail?.module?.url)

internal fun resolveSharePayload(detail: ModuleDetail?): ModuleSharePayload? {
    val url = resolveSourceUrl(detail) ?: return null
    val subject =
        detail
            ?.module
            ?.title
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return ModuleSharePayload(url = url, subject = subject)
}

internal fun canTranslateDetail(detail: ModuleDetail?): Boolean {
    if (detail == null) return false
    return !detail.module.summary.isNullOrBlank() ||
        !detail.readmeHtml.isNullOrBlank() ||
        detail.releases.any { !it.descriptionHtml.isNullOrBlank() } ||
        detail.betaReleases.any { !it.descriptionHtml.isNullOrBlank() } ||
        detail.snapshotReleases.any { !it.descriptionHtml.isNullOrBlank() }
}

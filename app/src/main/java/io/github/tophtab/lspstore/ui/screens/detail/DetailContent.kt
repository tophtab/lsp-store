@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.ModuleInstallRun
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.expectedPackage
import io.github.tophtab.lspstore.domain.usecase.UpdateChecker
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.domain.variant.selectInstallAsset
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalKomiType
import io.github.tophtab.lspstore.ui.variant.variantReasonText
import kotlinx.coroutines.flow.Flow

/** Regular sections keep a 20 dp gap; headings pass 10 dp so they hug their content. */
private fun LazyListScope.detailItem(
    key: String,
    bottomSpace: Dp = 20.dp,
    content: @Composable () -> Unit,
) {
    item(key = key) { Box(Modifier.padding(bottom = bottomSpace)) { content() } }
}

/**
 * One scrolling page: hero (with compact metadata strip), channel + resource
 * pickers, install controls, collapsible scope, AI, What's new, and README.
 * Once the inline install button scrolls out of view, a bottom-right floating
 * action button mirrors it.
 */
@Composable
internal fun DetailContent(
    readmeDocument: ReadmeDocument,
    releaseNotesDocument: ReleaseNotesDocument,
    state: ModuleDetailUiState,
    installProgress: Flow<ModuleInstallRun?>,
    detail: ModuleDetail,
    listState: LazyListState,
    onInstallAsset: (ResolvedInstallTarget) -> Unit,
    onProbeAssets: (Release, Boolean) -> Unit,
    onTranslateNotes: (String, String, Boolean) -> Unit,
    onOpenAuthor: (String) -> Unit,
    onCancel: () -> Unit,
    onSelectChannel: (ReleaseChannel) -> Unit,
    onRunAiExplain: () -> Unit,
    onRunAiAnalyze: () -> Unit,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
) {
    val channelReleases = remember(detail, state.channel) { detail.channelReleases(state.channel) }
    val releases = channelReleases.releases
    val latestRelease = channelReleases.latestRelease
    val totalReleaseCount =
        remember(detail) {
            (detail.releases + detail.betaReleases + detail.snapshotReleases)
                .mapTo(HashSet()) { it.tagName }
                .size
        }
    val hasMultipleChannels = detail.module.hasPreReleases || detail.snapshotReleases.isNotEmpty()
    // The release and asset are kept by name, not by object: the lists are
    // rebuilt whenever the detail or the probes change, and a saved object
    // would not survive the trip through the saved-state registry.
    var selectedReleaseTag by rememberSaveable(state.channel) {
        mutableStateOf("")
    }
    val selectedRelease =
        remember(channelReleases, selectedReleaseTag) {
            channelReleases.selectedRelease(selectedReleaseTag)
        }
    val apkAssets = remember(selectedRelease) { selectedRelease?.apkAssets.orEmpty() }
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val device by container.deviceProfileFlow.collectAsStateWithLifecycle()
    val aiConfig by container.aiConfig.configFlow.collectAsStateWithLifecycle()
    val emptyVariantState = remember { ModuleVariantState() }
    val variantState = state.variantState ?: emptyVariantState
    val probes =
        remember(state.probedRelease, state.probes, selectedRelease) {
            if (state.probedRelease == selectedRelease) state.probes else emptyMap()
        }
    val installedHint =
        remember(state.installed) {
            state.installed?.let(InstalledVariantHint::of)
        }
    val expectedPackageName =
        expectedPackage(
            installedPackage = state.installed?.packageName,
            repoPackage = detail.module.packageName,
        )
    val initialResolution =
        remember(device, selectedRelease, variantState, probes, installedHint, expectedPackageName) {
            selectedRelease?.let {
                container.resolveVariantUseCase.initial(it, variantState, device, expectedPackageName, installedHint, probes)
            }
        }
    val recommendationReady = state.probedRelease == selectedRelease && state.variantResolution != null
    val resolution = if (recommendationReady) state.variantResolution else initialResolution
    val decision = resolution?.decision
    val candidates = resolution?.candidates.orEmpty()
    val emptyTargetReason =
        resolveEmptyTargetReason(
            hasRelease = selectedRelease != null,
            apkCount = apkAssets.size,
            decision = decision,
        )
    LaunchedEffect(selectedRelease, device, variantState, installedHint, state.probeGeneration) {
        selectedRelease?.let { onProbeAssets(it, false) }
    }
    var userPickedAssetName by rememberSaveable(selectedRelease?.tagName) {
        mutableStateOf("")
    }
    val selectedAsset =
        selectInstallAsset(
            candidates = candidates,
            default = decision?.defaultAsset(),
            userPickedName = userPickedAssetName,
        )
    val selectedCandidate =
        remember(candidates, selectedAsset) {
            selectedAsset?.let { asset -> candidates.firstOrNull { it.asset.name == asset.name } }
        }
    val selectedTarget =
        if (selectedRelease != null && selectedAsset != null) {
            ResolvedInstallTarget.of(selectedRelease, selectedAsset, userPickedAssetName.isNotBlank()).let { target ->
                val meta = probes[selectedAsset.name]
                target.copy(apkPackageName = meta?.packageName, apkVersionCode = meta?.versionCode, apkVersionName = meta?.versionName)
            }
        } else {
            null
        }
    // The stored verdict is only a cache of a past decision: the resolver just
    // re-checked it against the release on screen. A stale NOT_APPLICABLE - a
    // framework upgrade, or the pre-1.2.0 API-number block - must not disable the
    // install button (#65, #69).
    val notApplicableReason =
        (decision as? VariantDecision.NotApplicable)
            ?.let { context.variantReasonText(it.reason) }
    var versionSheetVisible by rememberSaveable { mutableStateOf(false) }
    var assetSheetVisible by rememberSaveable { mutableStateOf(false) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    val currentRelease = selectedRelease
    var whatsNewExpanded by rememberSaveable(currentRelease?.tagName) { mutableStateOf(false) }
    val parsedNotes = rememberReleaseNotes(currentRelease?.descriptionHtml, detail.module.url, releaseNotesDocument)
    val notesText = parsedNotes?.plainText
    val notesRichBlocks = parsedNotes?.richBlocks
    val readme = if (state.showTranslation) state.translatedReadmeHtml ?: detail.readmeHtml else detail.readmeHtml
    val parsedReadme = rememberReadmeDocument(readme, detail.module.url, readmeDocument)
    val readmeBlocks = parsedReadme?.blocks
    val documentId = parsedReadme?.documentId.orEmpty()
    var expandedPaths by rememberSaveable(documentId, stateSaver = ReadmeExpandedPathsSaver) { mutableStateOf(emptySet<String>()) }
    val readmeItems =
        remember(readmeBlocks, documentId, expandedPaths) {
            readmeLazyItems(readmeBlocks.orEmpty(), documentId, expandedPaths)
        }
    val tableScrollStates = remember(documentId) { mutableMapOf<String, ScrollState>() }
    val readmeStyle = LocalKomiType.current.styleFor(KomiTextRole.Body).copy(fontSize = 14.sp, lineHeight = 22.5.sp)
    val afterReadme = if (state.installLogs.isEmpty()) 0.dp else 20.dp
    // The page knows which release is selected, so it asks for that release's
    // notes translation. A manual translate request is handled once for the
    // release on screen; only the auto-translate setting keeps translating new
    // releases as the user switches between them.
    var handledTranslateRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(
        state.showTranslation,
        state.autoTranslate,
        state.translateRequest,
        currentRelease?.tagName,
        notesText,
    ) {
        val tag = currentRelease?.tagName
        if (!state.showTranslation || tag == null || notesText.isNullOrBlank()) {
            return@LaunchedEffect
        }
        val manualRequest = state.translateRequest != handledTranslateRequest
        if (manualRequest) handledTranslateRequest = state.translateRequest
        if (manualRequest || state.autoTranslate) {
            onTranslateNotes(tag, notesText, manualRequest)
        }
    }

    val installScrolledAway by remember(listState) {
        derivedStateOf {
            val visible = listState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf false
            if (visible.any { it.key == "install" }) return@derivedStateOf false
            val firstKey = visible.first().key
            firstKey != "hero" && firstKey != "pickers"
        }
    }

    val (latestVersion, updateAvailable) =
        remember(detail.module, state.channel, state.installed, state.variantState?.confirmedInstall) {
            val latestEntry = detail.module.latestEntryFor(state.channel)
            val installed = state.installed
            val hasUpdate =
                installed != null &&
                    latestEntry != null &&
                    UpdateChecker.isUpdateAvailable(
                        latest = latestEntry.first,
                        installed = installed,
                        publishedRaw = latestEntry.second,
                        confirmed = state.variantState?.confirmedInstall,
                    )
            latestEntry?.first to hasUpdate
        }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 84.dp + bottomInset),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            detailItem(key = "hero", bottomSpace = 14.dp) {
                DetailHero(
                    module = detail.module,
                    installed = state.installed,
                    summary = if (state.showTranslation) state.translatedSummary ?: detail.module.summary.orEmpty() else detail.module.summary.orEmpty(),
                    collaborators = detail.collaborators,
                    totalReleaseCount = totalReleaseCount,
                    selectedAssetSize = selectedAsset?.size,
                    pending = state.pendingInstall != null,
                    updateAvailable = updateAvailable,
                    latestVersion = latestVersion,
                    onOpenAuthor = onOpenAuthor,
                )
            }

            detailItem(key = "pickers", bottomSpace = 10.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasMultipleChannels) {
                        ReleaseChannelRow(
                            channel = state.channel,
                            hasPreReleases = detail.module.hasPreReleases,
                            onSelect = onSelectChannel,
                        )
                    }
                    VersionAssetPickerRow(
                        selectedRelease = selectedRelease,
                        selectedAsset = selectedAsset,
                        selectedCandidate = selectedCandidate,
                        apkCount = apkAssets.size,
                        onOpenVersions = { versionSheetVisible = true },
                        onOpenAssets = {
                            assetSheetVisible = true
                            selectedRelease?.let {
                                if (shouldProbeOnOpenAssets(it, state)) {
                                    onProbeAssets(it, true)
                                }
                            }
                        },
                    )
                }
            }

            detailItem(key = "install", bottomSpace = 20.dp) {
                val run by installProgress.collectAsStateWithLifecycle(initialValue = state.activeInstall)
                InstallControls(
                    run = run,
                    state = state,
                    targetVersion = selectedRelease?.version,
                    target = selectedTarget,
                    installEnabled = selectedTarget != null,
                    emptyTargetReason = emptyTargetReason,
                    notApplicableReason =
                        when {
                            selectedRelease == null && selectedReleaseTag.isNotBlank() -> stringResource(R.string.detail_resources_unavailable)
                            selectedRelease == null || apkAssets.isEmpty() -> stringResource(R.string.detail_latest_unavailable)
                            else -> notApplicableReason
                        },
                    onInstall = {
                        // The button is only enabled with a selected asset, and the
                        // resource row above already shows which one it installs;
                        // changing it is one tap away.
                        selectedTarget?.let(onInstallAsset)
                    },
                    onCancel = onCancel,
                )
            }

            if (detail.scope.isNotEmpty()) {
                detailItem(key = "scope", bottomSpace = 20.dp) {
                    ScopeSection(scope = detail.scope)
                }
            }

            // No model configured means no AI buttons, not an empty AI block.
            if (aiConfig.ready) {
                detailItem(key = "ai", bottomSpace = 20.dp) {
                    ModuleAiSection(
                        explain = state.aiExplain,
                        analyze = state.aiAnalyze,
                        onRunExplain = onRunAiExplain,
                        onRunAnalyze = onRunAiAnalyze,
                    )
                }
            }

            if (notesText != null && currentRelease != null) {
                detailItem(key = "whats_new_header", bottomSpace = 10.dp) {
                    SectionHeading(stringResource(R.string.detail_whats_new))
                }
                detailItem(key = "whats_new", bottomSpace = 20.dp) {
                    val translated = if (state.showTranslation) state.translatedNotes[currentRelease.tagName] else null
                    WhatsNewCard(
                        release = currentRelease,
                        notes = translated ?: notesText,
                        richBlocks = if (translated == null) notesRichBlocks else null,
                        expanded = whatsNewExpanded,
                        onToggleExpanded = { whatsNewExpanded = !whatsNewExpanded },
                        onImageClick = { previewImageUrl = it },
                    )
                }
            }

            detailItem(key = "about_header", bottomSpace = 10.dp) {
                SectionHeading(stringResource(R.string.detail_about))
            }
            when {
                readmeBlocks == null -> {
                    detailItem(key = "about_loading", bottomSpace = afterReadme + 12.dp) {
                        Box(Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.CenterStart) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }

                readmeBlocks.isEmpty() -> {
                    detailItem(key = "about", bottomSpace = afterReadme + 12.dp) {
                        KomiText(
                            stringResource(R.string.detail_no_readme),
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    itemsIndexed(
                        items = readmeItems,
                        key = { _, item -> item.key },
                        contentType = { _, item ->
                            when (item) {
                                is ReadmeLazyItem.Block -> item.block::class
                                is ReadmeLazyItem.Details -> ReadmeLazyItem.Details::class
                                is ReadmeLazyItem.TableRow -> ReadmeLazyItem.TableRow::class
                                is ReadmeLazyItem.Gallery -> ReadmeLazyItem.Gallery::class
                            }
                        },
                    ) { index, item ->
                        val tableScroll =
                            if (item is ReadmeLazyItem.TableRow && item.row.cells.size > 3) {
                                val tableKey = item.key.substringBefore("/row:")
                                tableScrollStates.getOrPut(tableKey) { ScrollState(0) }
                            } else {
                                null
                            }
                        ReadmeLazyItemView(
                            item = item,
                            bodyStyle = readmeStyle,
                            onToggle = { path -> expandedPaths = if (path in expandedPaths) expandedPaths - path else expandedPaths + path },
                            isFirst = index == 0,
                            isLast = index == readmeItems.lastIndex,
                            tableScrollState = tableScroll,
                            onImageClick = { previewImageUrl = it },
                            modifier = Modifier.padding(bottom = if (index == readmeItems.lastIndex) afterReadme else 0.dp),
                        )
                    }
                }
            }

            if (state.installLogs.isNotEmpty()) {
                detailItem(key = "logs_header", bottomSpace = 10.dp) {
                    SectionHeading(stringResource(R.string.detail_logs))
                }
                detailItem(key = "logs", bottomSpace = 0.dp) {
                    InstallLogCard(lines = state.installLogs)
                }
            }
        }

        DetailInstallFab(
            visible = installScrolledAway,
            state = state,
            installProgress = installProgress,
            targetVersion = selectedRelease?.version,
            target = selectedTarget,
            installEnabled = selectedTarget != null,
            emptyTargetReason = emptyTargetReason,
            onInstall = { selectedTarget?.let(onInstallAsset) },
            onCancel = onCancel,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + bottomInset),
        )
    }

    if (versionSheetVisible) {
        ModalBottomSheet(onDismissRequest = { versionSheetVisible = false }) {
            VersionSheetContent(
                releases = releases,
                selectedRelease = selectedRelease,
                latestRelease = latestRelease,
                installedVersionCode = state.installed?.versionCode,
                installedVersionName = state.installed?.versionName,
                onSelect = { release ->
                    selectedReleaseTag = release.tagName
                    versionSheetVisible = false
                },
            )
        }
    }

    if (assetSheetVisible) {
        ModalBottomSheet(onDismissRequest = { assetSheetVisible = false }) {
            AssetSheetContent(
                candidates = candidates,
                selectedAsset = selectedAsset,
                isProbing = state.isProbing && state.probedRelease == selectedRelease,
                onSelect = { asset ->
                    userPickedAssetName = asset.name
                    assetSheetVisible = false
                },
            )
        }
    }

    previewImageUrl?.let { url ->
        ReadmeImageLightbox(
            imageUrl = url,
            onDismiss = { previewImageUrl = null },
        )
    }
}

internal fun shouldProbeOnOpenAssets(
    release: Release?,
    state: ModuleDetailUiState,
): Boolean {
    if (release == null || release.apkAssets.size <= 1) return false
    if (state.probedRelease != release) return true
    if (state.isProbing) return false
    if (state.variantResolution == null) return true
    return release.apkAssets.any { it.name !in state.probes }
}

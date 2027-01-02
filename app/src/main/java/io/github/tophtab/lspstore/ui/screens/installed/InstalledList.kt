package io.github.tophtab.lspstore.ui.screens.installed

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.ui.components.PullToRefreshBox
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.flow.Flow

internal data class InstalledListActions(
    val onOpenModule: (String) -> Unit,
    val onLinkModule: (String) -> Unit,
    val onUnlinkModule: (String) -> Unit,
    val onUpdate: (UpdateInfo) -> Unit,
    val onCancel: (String) -> Unit,
    val onChooseVariant: (String) -> Unit,
    val onSkipVersion: (UpdateInfo) -> Unit,
    val onToggleIgnoreUpdate: (String) -> Unit,
    val onTogglePreReleases: (String) -> Unit,
    val onUninstall: (String, String) -> Unit,
)

@Composable
internal fun InstalledList(
    state: InstalledUiState,
    progressFor: (String) -> Flow<BatchInstallState?>,
    updates: List<UpdateInfo>,
    upToDate: List<InstalledModule>,
    unknown: List<InstalledModule>,
    showRepository: Boolean,
    listState: LazyListState,
    fabVisible: Boolean,
    onRefresh: () -> Unit,
    actions: InstalledListActions,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
) {
    val pendingPackages = remember(state.pendingInstalls) { state.pendingPackages() }

    fun isUpdateIgnored(
        installedPackage: String,
        repoPackageName: String?,
    ): Boolean =
        installedPackage in state.ignoredUpdates ||
            (repoPackageName != null && repoPackageName in state.ignoredUpdates)

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Extra bottom room so the last row stays tappable
            // behind the update-all FAB. Each row carries 10.dp bottom spacing,
            // so the trailing padding adds the remaining 22.dp / 86.dp.
            contentPadding =
                PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = (if (fabVisible) 86.dp else 22.dp) + bottomInset,
                ),
        ) {
            // Permanent positive-height anchor at index 0 so LazyColumn stays
            // anchored to the top as streamed updates prepend above upToDate rows,
            // while still preserving scroll position when the user scrolls down.
            item(key = "anchor:top", contentType = "anchor") {
                Spacer(Modifier.height(6.dp))
            }
            when {
                showRepository -> {
                    if (updates.isNotEmpty()) {
                        item(key = "header:updates", contentType = "subheader") {
                            ListSubheader(
                                text = stringResource(R.string.installed_section_updates, updates.size),
                                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
                            )
                        }
                    }
                    items(updates, key = { "u:${it.module.packageName}" }, contentType = { "update" }) { info ->
                        val progress = remember(progressFor, info.module.packageName) { progressFor(info.module.packageName) }
                        val install by progress.collectAsStateWithLifecycle(
                            initialValue = state.rowStates[info.module.packageName] ?: state.detailRuns[info.module.packageName],
                        )
                        UpdateRow(
                            info = info,
                            install = install,
                            isPendingConfirmation =
                                info.module.packageName in pendingPackages ||
                                    info.installed.packageName in pendingPackages,
                            isUpdateIgnored =
                                isUpdateIgnored(
                                    info.installed.packageName,
                                    info.module.packageName,
                                ),
                            onOpen = { actions.onOpenModule(info.module.packageName) },
                            onUpdate = { actions.onUpdate(info) },
                            onCancel = {
                                actions.onCancel(info.module.packageName)
                            },
                            onChooseVariant = {
                                actions.onChooseVariant(info.module.packageName)
                            },
                            onSkipVersion = { actions.onSkipVersion(info) },
                            onToggleIgnoreUpdate = {
                                actions.onToggleIgnoreUpdate(info.module.packageName)
                            },
                            onUnlink =
                                if (info.installed.packageName != info.module.packageName) {
                                    { actions.onUnlinkModule(info.installed.packageName) }
                                } else {
                                    null
                                },
                            preReleasesEnabled =
                                info.module.packageName in state.preReleases,
                            canTrackPreReleases = info.module.hasPreReleases,
                            onTogglePreReleases = {
                                actions.onTogglePreReleases(info.module.packageName)
                            },
                            onUninstall = {
                                actions.onUninstall(
                                    info.installed.packageName,
                                    info.module.title,
                                )
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                    if (updates.isNotEmpty() && upToDate.isNotEmpty()) {
                        item(key = "header:current", contentType = "subheader") {
                            ListSubheader(
                                text = stringResource(R.string.installed_section_current, upToDate.size),
                                modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                            )
                        }
                    }
                    items(upToDate, key = { "c:${it.packageName}" }, contentType = { "installed" }) { module ->
                        val repoPackage = state.repoPackageByInstalled[module.packageName]
                        InstalledRow(
                            module = module,
                            repoPackageName = repoPackage,
                            isUpdateIgnored =
                                isUpdateIgnored(
                                    module.packageName,
                                    repoPackage,
                                ),
                            onClick = {
                                actions.onOpenModule(
                                    repoPackage ?: module.packageName,
                                )
                            },
                            onChooseVariant =
                                repoPackage?.let { name ->
                                    { actions.onChooseVariant(name) }
                                },
                            onToggleIgnoreUpdate =
                                repoPackage?.let { name ->
                                    { actions.onToggleIgnoreUpdate(name) }
                                },
                            onUnlink =
                                if (repoPackage != null && repoPackage != module.packageName) {
                                    { actions.onUnlinkModule(module.packageName) }
                                } else {
                                    null
                                },
                            onLink = null,
                            preReleasesEnabled = repoPackage != null && repoPackage in state.preReleases,
                            canTrackPreReleases = repoPackage != null && repoPackage in state.preReleaseCapable,
                            onTogglePreReleases =
                                repoPackage?.let { name ->
                                    { actions.onTogglePreReleases(name) }
                                },
                            onUninstall = {
                                actions.onUninstall(module.packageName, module.label)
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                }

                else -> {
                    items(unknown, key = { "x:${it.packageName}" }, contentType = { "installed" }) { module ->
                        InstalledRow(
                            module = module,
                            repoPackageName = null,
                            isUpdateIgnored = false,
                            onClick = null,
                            onChooseVariant = null,
                            onToggleIgnoreUpdate = null,
                            onUnlink = null,
                            onLink = { actions.onLinkModule(module.packageName) },
                            preReleasesEnabled = false,
                            canTrackPreReleases = false,
                            onTogglePreReleases = null,
                            onUninstall = {
                                actions.onUninstall(module.packageName, module.label)
                            },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ListSubheader(
    text: String,
    modifier: Modifier = Modifier,
) {
    KomiText(
        text = text,
        role = KomiTextRole.Label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(horizontal = 4.dp),
        maxLines = 1,
    )
}

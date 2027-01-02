package io.github.tophtab.lspstore.ui.screens.installed

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.domain.usecase.isActive
import io.github.tophtab.lspstore.ui.components.ModuleAvatar
import io.github.tophtab.lspstore.ui.components.PackageAvatar
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.Link
import io.github.tophtab.lspstore.ui.design.OpenInNew
import io.github.tophtab.lspstore.ui.design.SystemUpdate
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun UpdateRow(
    info: UpdateInfo,
    install: BatchInstallState?,
    isPendingConfirmation: Boolean = false,
    isUpdateIgnored: Boolean,
    onOpen: () -> Unit,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onChooseVariant: () -> Unit,
    onSkipVersion: () -> Unit,
    onToggleIgnoreUpdate: () -> Unit,
    onUnlink: (() -> Unit)?,
    preReleasesEnabled: Boolean,
    canTrackPreReleases: Boolean,
    onTogglePreReleases: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var actionsOpen by remember { mutableStateOf(false) }
    val active = install?.takeIf { it.phase.isActive }
    val pending =
        install?.takeIf { it.phase == BatchInstallPhase.PENDING_CONFIRMATION }
            ?: if (isPendingConfirmation) BatchInstallState(phase = BatchInstallPhase.PENDING_CONFIRMATION) else null
    KomiSurface(
        modifier = modifier.fillMaxWidth(),
        onClick = onOpen,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ModuleAvatar(
                info.module,
                size = 46,
                installed = info.installed,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                KomiText(
                    text = info.module.title,
                    role = KomiTextRole.TitleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                KomiText(
                    text =
                        stringResource(
                            R.string.installed_version_arrow,
                            info.installed.versionName ?: "?",
                            info.latest.versionName,
                        ),
                    role = KomiTextRole.MonoSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            when {
                active != null -> {
                    InstallPill(
                        state = active,
                        // Once the APK is downloaded and waiting for the installer
                        // there is nothing left to cancel.
                        onCancel =
                            if (
                                active.phase == BatchInstallPhase.QUEUED ||
                                active.phase == BatchInstallPhase.PREPARING ||
                                active.phase == BatchInstallPhase.DOWNLOADING
                            ) {
                                onCancel
                            } else {
                                null
                            },
                    )
                }

                install?.phase == BatchInstallPhase.COMPLETED && install.noticeVisible -> {
                    InstallPill(state = install, onCancel = null)
                }

                pending != null -> {
                    InstallPill(state = pending, onCancel = null)
                }

                install?.phase == BatchInstallPhase.FAILED && install.noticeVisible -> {
                    InstallPill(state = install, onCancel = onUpdate, retry = true)
                }

                // Cancelled/skipped rows, and terminal marks that already
                // expired, go back to the normal action. Other rows installing
                // never disables this one: each update runs on its own chain.
                else -> {
                    KomiButton(
                        onClick = onUpdate,
                        label = stringResource(R.string.action_update),
                        variant = KomiButtonVariant.Primary,
                        size = KomiButtonSize.Small,
                        leadingIcon = Icons.Filled.SystemUpdate,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            MoreActionsButton { actionsOpen = true }
        }
    }

    if (actionsOpen) {
        ModuleActionsSheet(
            title = info.module.title,
            repoPackageName = info.module.packageName,
            isUpdateIgnored = isUpdateIgnored,
            onDismiss = { actionsOpen = false },
            onChooseVariant = onChooseVariant,
            onSkipVersion = onSkipVersion,
            onToggleIgnoreUpdate = onToggleIgnoreUpdate,
            onUnlink = onUnlink,
            preReleasesEnabled = if (canTrackPreReleases) preReleasesEnabled else null,
            onTogglePreReleases = onTogglePreReleases,
            onUninstall = onUninstall,
        )
    }
}

@Composable
internal fun InstalledRow(
    module: InstalledModule,
    repoPackageName: String?,
    isUpdateIgnored: Boolean,
    onClick: (() -> Unit)?,
    onChooseVariant: (() -> Unit)?,
    onToggleIgnoreUpdate: (() -> Unit)?,
    onUnlink: (() -> Unit)?,
    onLink: (() -> Unit)?,
    preReleasesEnabled: Boolean,
    canTrackPreReleases: Boolean,
    onTogglePreReleases: (() -> Unit)?,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var actionsOpen by remember { mutableStateOf(false) }
    // Some LSPosed modules have no launcher activity. For those, the Open action
    // is intentionally absent; the More menu still exposes variant/update
    // actions and uninstall.
    // Key on versionCode too so an update that adds/removes a launcher is picked
    // up without leaving and re-entering the screen.
    val launchIntent by produceState<Intent?>(initialValue = null, module.packageName, module.versionCode) {
        value = resolveLaunchIntent { context.packageManager.getLaunchIntentForPackage(module.packageName) }
    }

    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PackageAvatar(
                packageName = module.packageName,
                label = module.label,
                lastUpdateTime = module.lastUpdateTime,
                size = 46,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f, fill = true)) {
                KomiText(
                    text = module.label,
                    role = KomiTextRole.TitleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                KomiText(
                    text = module.versionName ?: "?",
                    role = KomiTextRole.MonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp).fillMaxWidth(),
                )
            }

            if (onLink != null) {
                Spacer(Modifier.width(2.dp))
                IconButton(
                    onClick = onLink,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = stringResource(R.string.import_link),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (launchIntent != null) {
                Spacer(Modifier.width(2.dp))
                IconButton(
                    onClick = { runCatching { context.startActivity(launchIntent) } },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = stringResource(R.string.detail_open_app),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(Modifier.width(4.dp))
            MoreActionsButton { actionsOpen = true }
        }
    }
    KomiSurface(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )

    if (actionsOpen) {
        ModuleActionsSheet(
            title = module.label,
            repoPackageName = repoPackageName,
            isUpdateIgnored = isUpdateIgnored,
            onDismiss = { actionsOpen = false },
            onChooseVariant = onChooseVariant,
            onToggleIgnoreUpdate = onToggleIgnoreUpdate,
            onUnlink = onUnlink,
            preReleasesEnabled = if (canTrackPreReleases) preReleasesEnabled else null,
            onTogglePreReleases = onTogglePreReleases,
            onUninstall = onUninstall,
        )
    }
}

internal suspend fun <T> resolveLaunchIntent(lookup: () -> T?): T? = withContext(Dispatchers.IO) { runCatching(lookup).getOrNull() }

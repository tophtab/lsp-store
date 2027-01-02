package io.github.tophtab.lspstore.ui.screens.detail

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.ModuleInstallRun
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.model.installAction
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.ui.design.Download
import io.github.tophtab.lspstore.ui.design.KomiExtendedFab
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.OpenInNew
import io.github.tophtab.lspstore.ui.design.Stop
import io.github.tophtab.lspstore.ui.design.SystemUpdate
import io.github.tophtab.lspstore.ui.screens.installed.resolveLaunchIntent
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.flow.Flow

internal enum class EmptyTargetReason {
    NO_RELEASE,
    NO_APK,
    INCOMPATIBLE,
}

internal fun resolveEmptyTargetReason(
    hasRelease: Boolean,
    apkCount: Int,
    decision: VariantDecision?,
): EmptyTargetReason =
    when {
        !hasRelease -> EmptyTargetReason.NO_RELEASE
        apkCount == 0 -> EmptyTargetReason.NO_APK
        decision is VariantDecision.NotApplicable -> EmptyTargetReason.INCOMPATIBLE
        else -> EmptyTargetReason.NO_RELEASE
    }

internal fun emptyTargetLabelRes(reason: EmptyTargetReason): Int =
    when (reason) {
        EmptyTargetReason.NO_RELEASE -> R.string.detail_no_release
        EmptyTargetReason.NO_APK -> R.string.detail_no_apk
        EmptyTargetReason.INCOMPATIBLE -> R.string.detail_incompatible
    }

internal data class InstallButtonModel(
    val label: String,
    val fabLabel: String,
    val subtitle: String?,
    val progress: Float?,
    val active: Boolean,
    val cancellable: Boolean,
    val enabled: Boolean,
    val action: InstallAction?,
)

@Composable
internal fun rememberInstallButtonModel(
    state: ModuleDetailUiState,
    run: ModuleInstallRun?,
    targetVersion: ModuleVersion?,
    target: ResolvedInstallTarget?,
    installEnabled: Boolean,
    emptyTargetReason: EmptyTargetReason = EmptyTargetReason.NO_RELEASE,
): InstallButtonModel {
    val queued = run?.takeIf { it.stage == InstallStage.QUEUED || it.stage == InstallStage.PREPARING }
    val downloading = run?.takeIf { it.stage == InstallStage.DOWNLOADING }
    val installing = run?.stage == InstallStage.INSTALLING || run?.stage == InstallStage.WAITING_TO_INSTALL
    val pending = state.pendingInstall != null || run?.stage == InstallStage.PENDING_CONFIRMATION
    val active = queued != null || downloading != null || installing || pending
    val cancellable = queued != null || downloading != null
    val action = target?.let { installAction(it, state.installed, state.variantState) }

    val label =
        when {
            pending -> {
                stringResource(R.string.pending_install)
            }

            run?.stage == InstallStage.PREPARING -> {
                stringResource(R.string.installed_state_preparing)
            }

            run?.stage == InstallStage.WAITING_TO_INSTALL -> {
                stringResource(R.string.installed_state_waiting)
            }

            queued != null -> {
                stringResource(R.string.detail_queued)
            }

            downloading != null -> {
                stringResource(R.string.detail_downloading)
            }

            installing -> {
                stringResource(R.string.detail_installing)
            }

            target == null -> {
                stringResource(emptyTargetLabelRes(emptyTargetReason))
            }

            else -> {
                val versionName = target.apkVersionName ?: targetVersion?.versionName ?: target.asset.name
                when (action!!) {
                    InstallAction.INSTALL -> stringResource(R.string.detail_install, versionName)
                    InstallAction.UPDATE -> stringResource(R.string.detail_update_to, versionName)
                    InstallAction.REINSTALL -> stringResource(R.string.detail_reinstall, versionName)
                    InstallAction.DOWNGRADE -> stringResource(R.string.detail_downgrade, versionName)
                }
            }
        }
    val fabLabel =
        when {
            downloading?.progress != null -> "${(downloading.progress.coerceIn(0f, 1f) * 100).toInt()}%"
            else -> label
        }
    val subtitle =
        downloading?.let {
            stringResource(
                R.string.download_progress,
                formatByteSize(it.downloaded),
                formatByteSize(it.total),
            ) + " · " + stringResource(R.string.download_tap_to_cancel)
        }

    return InstallButtonModel(
        label = label,
        fabLabel = fabLabel,
        subtitle = subtitle,
        progress = downloading?.progress,
        active = active,
        cancellable = cancellable,
        enabled = cancellable || (!active && installEnabled),
        action = action,
    )
}

/**
 * Primary install button whose background fills with download progress and
 * doubles as the cancel control while a transfer is running. When the module
 * is installed and exposes a launcher activity, a paired Open button sits
 * beside it.
 */
@Composable
internal fun InstallControls(
    state: ModuleDetailUiState,
    run: ModuleInstallRun? = state.activeInstall,
    targetVersion: ModuleVersion?,
    target: ResolvedInstallTarget?,
    installEnabled: Boolean,
    emptyTargetReason: EmptyTargetReason = EmptyTargetReason.NO_RELEASE,
    notApplicableReason: String?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val model =
        rememberInstallButtonModel(
            state = state,
            run = run,
            targetVersion = targetVersion,
            target = target,
            installEnabled = installEnabled,
            emptyTargetReason = emptyTargetReason,
        )
    val packageName = state.installed?.packageName
    val launchIntent by produceState<Intent?>(
        initialValue = null,
        packageName,
        state.installed?.versionCode,
    ) {
        value =
            if (packageName == null) {
                null
            } else {
                resolveLaunchIntent { context.packageManager.getLaunchIntentForPackage(packageName) }
            }
    }
    val leadingIcon =
        when {
            model.active -> null
            model.action == InstallAction.UPDATE -> Icons.Filled.SystemUpdate
            else -> Icons.Filled.Download
        }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InstallActionButton(
                label = model.label,
                subtitle = model.subtitle,
                progress = model.progress,
                active = model.active,
                enabled = model.enabled,
                leadingIcon = leadingIcon,
                onClick = if (model.cancellable) onCancel else onInstall,
                modifier = Modifier.weight(1f),
            )
            val openIntent = launchIntent
            if (openIntent != null && !model.active) {
                OpenAppActionButton(
                    onClick = { runCatching { context.startActivity(openIntent) } },
                )
            }
        }

        if (notApplicableReason != null) {
            KomiText(
                text = notApplicableReason,
                role = KomiTextRole.Label,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * Floating install/update button shown in the bottom-right corner once the
 * inline install button scrolls out of view, matching InstalledScreen's FAB.
 */
@Composable
internal fun DetailInstallFab(
    visible: Boolean,
    state: ModuleDetailUiState,
    installProgress: Flow<ModuleInstallRun?>,
    targetVersion: ModuleVersion?,
    target: ResolvedInstallTarget?,
    installEnabled: Boolean,
    emptyTargetReason: EmptyTargetReason = EmptyTargetReason.NO_RELEASE,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val show = visible && (state.activeInstall != null || state.pendingInstall != null || installEnabled)
    AnimatedVisibility(
        visible = show,
        enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.88f),
        exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.88f),
        modifier = modifier,
    ) {
        val run by installProgress.collectAsStateWithLifecycle(initialValue = state.activeInstall)
        val model =
            rememberInstallButtonModel(
                state = state,
                run = run,
                targetVersion = targetVersion,
                target = target,
                installEnabled = installEnabled,
                emptyTargetReason = emptyTargetReason,
            )
        val icon =
            when {
                model.cancellable -> Icons.Filled.Stop
                model.active -> null
                model.action == InstallAction.UPDATE -> Icons.Filled.SystemUpdate
                else -> Icons.Filled.Download
            }
        KomiExtendedFab(
            onClick = {
                when {
                    model.cancellable -> onCancel()
                    !model.active && installEnabled -> onInstall()
                }
            },
            label = model.fabLabel,
            icon = icon,
        )
    }
}

@Composable
private fun OpenAppActionButton(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Box(
        modifier =
            Modifier
                .heightIn(min = 52.dp)
                .clip(shape)
                .background(colors.primaryContainer)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(17.dp),
            )
            KomiText(
                text = stringResource(R.string.detail_open_app),
                role = KomiTextRole.LabelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.onPrimaryContainer,
                maxLines = 1,
            )
        }
    }
}

/**
 * Dual-layer contrast-safe action bar: when idle, renders solid `primary` +
 * `onPrimary`; while transferring, renders `primaryContainer` + `onPrimaryContainer`
 * as the base layer and clips a `primary` + `onPrimary` layer to the live progress
 * width so text stays sharp across the progress boundary in every palette.
 */
@Composable
private fun InstallActionButton(
    label: String,
    subtitle: String?,
    progress: Float?,
    active: Boolean,
    enabled: Boolean,
    leadingIcon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val animatedProgressState =
        animateFloatAsState(
            targetValue = (progress ?: 0f).coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = 320),
            label = "install-progress",
        )
    val baseBg =
        when {
            active -> colors.primaryContainer
            enabled -> colors.primary
            else -> colors.surfaceContainerHigh
        }
    val baseFg =
        when {
            active -> colors.onPrimaryContainer
            enabled -> colors.onPrimary
            else -> colors.onSurface.copy(alpha = 0.42f)
        }

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(shape)
                .background(baseBg)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics {
                    if (active && progress != null) {
                        progressBarRangeInfo = ProgressBarRangeInfo(progress.coerceIn(0f, 1f), 0f..1f)
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        ActionLabelContent(
            label = label,
            subtitle = subtitle,
            leadingIcon = leadingIcon,
            contentColor = baseFg,
        )
        if (active && progress != null) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .clearAndSetSemantics {}
                        .drawWithContent {
                            val fraction = animatedProgressState.value.coerceIn(0f, 1f)
                            if (fraction > 0f) {
                                clipRect(right = size.width * fraction) {
                                    drawRect(colors.primary)
                                    this@drawWithContent.drawContent()
                                }
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                ActionLabelContent(
                    label = label,
                    subtitle = subtitle,
                    leadingIcon = leadingIcon,
                    contentColor = colors.onPrimary,
                )
            }
        }
    }
}

@Composable
private fun ActionLabelContent(
    label: String,
    subtitle: String?,
    leadingIcon: ImageVector?,
    contentColor: Color,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            KomiText(
                text = label,
                role = KomiTextRole.TitleSmall,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        subtitle?.let {
            Spacer(Modifier.height(2.dp))
            KomiText(
                text = it,
                role = KomiTextRole.LabelSmall,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

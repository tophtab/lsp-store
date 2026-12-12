package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.ModuleInstallRun
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.model.installAction
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

/**
 * Primary install button whose background fills with download progress and
 * doubles as the cancel control while a transfer is running.
 */
@Composable
internal fun InstallControls(
    state: ModuleDetailUiState,
    run: ModuleInstallRun? = state.activeInstall,
    targetVersion: ModuleVersion?,
    target: ResolvedInstallTarget?,
    installEnabled: Boolean,
    notApplicableReason: String?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    val queued = run?.takeIf { it.stage == InstallStage.QUEUED || it.stage == InstallStage.PREPARING }
    val downloading = run?.takeIf { it.stage == InstallStage.DOWNLOADING }
    val installing = run?.stage == InstallStage.INSTALLING || run?.stage == InstallStage.WAITING_TO_INSTALL
    val pending = state.pendingInstall != null || run?.stage == InstallStage.PENDING_CONFIRMATION
    val active = queued != null || downloading != null || installing || pending

    Column {
        val buttonLabel = when {
            pending -> stringResource(R.string.pending_install)
            run?.stage == InstallStage.PREPARING -> stringResource(R.string.installed_state_preparing)
            run?.stage == InstallStage.WAITING_TO_INSTALL -> stringResource(R.string.installed_state_waiting)
            queued != null -> stringResource(R.string.detail_queued)
            downloading != null -> stringResource(R.string.detail_downloading)
            installing -> stringResource(R.string.detail_installing)
            target == null -> stringResource(R.string.detail_no_release)
            else -> {
                val versionName = target.apkVersionName ?: targetVersion?.versionName ?: target.asset.name
                when (installAction(target, state.installed, state.variantState)) {
                    InstallAction.INSTALL -> stringResource(R.string.detail_install, versionName)
                    InstallAction.UPDATE -> stringResource(R.string.detail_update_to, versionName)
                    InstallAction.REINSTALL -> stringResource(R.string.detail_reinstall, versionName)
                    InstallAction.DOWNGRADE -> stringResource(R.string.detail_downgrade, versionName)
                }
            }
        }
        val buttonSubtitle = downloading?.let {
            stringResource(
                R.string.download_progress,
                formatByteSize(it.downloaded),
                formatByteSize(it.total),
            ) + " · " + stringResource(R.string.download_tap_to_cancel)
        }

        InstallActionButton(
            label = buttonLabel,
            subtitle = buttonSubtitle,
            progress = downloading?.progress,
            active = active,
            enabled = queued != null || downloading != null || (!active && installEnabled),
            leadingIcon = if (active) null else Icons.Filled.Download,
            onClick = if (queued != null || downloading != null) onCancel else onInstall,
        )

        if (notApplicableReason != null) {
            KomiText(
                text = notApplicableReason,
                role = KomiTextRole.Label,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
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
    val animatedProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 320),
        label = "install-progress",
    )
    val baseBg = when {
        active -> colors.primaryContainer
        enabled -> colors.primary
        else -> colors.surfaceContainerHigh
    }
    val baseFg = when {
        active -> colors.onPrimaryContainer
        enabled -> colors.onPrimary
        else -> colors.onSurface.copy(alpha = 0.42f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(baseBg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ActionLabelContent(
            label = label,
            subtitle = subtitle,
            leadingIcon = leadingIcon,
            contentColor = baseFg,
        )
        if (active && progress != null && animatedProgress > 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawWithContent {
                        clipRect(right = size.width * animatedProgress) {
                            drawRect(colors.primary)
                            this@drawWithContent.drawContent()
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
                role = KomiTextRole.Title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.5.sp,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        subtitle?.let {
            Spacer(Modifier.height(2.dp))
            KomiText(
                text = it,
                role = KomiTextRole.Label,
                fontSize = 11.sp,
                color = contentColor.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

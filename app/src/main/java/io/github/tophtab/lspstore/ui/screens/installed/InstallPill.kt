package io.github.tophtab.lspstore.ui.screens.installed

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import java.text.NumberFormat

/**
 * The update pill while a row is transferring or installing. Uses dual-layer
 * clipped rendering so text stays at full contrast on both the unfilled tonal
 * portion and the filled primary portion across every light/dark palette.
 */
@Composable
internal fun InstallPill(
    state: BatchInstallState,
    onCancel: (() -> Unit)?,
    retry: Boolean = false,
) {
    val failed = state.phase == BatchInstallPhase.FAILED
    val colors = MaterialTheme.colorScheme
    val baseBg = if (failed) colors.errorContainer else colors.primaryContainer
    val baseFg = if (failed) colors.onErrorContainer else colors.onPrimaryContainer
    val fillBg = colors.primary
    val fillFg = colors.onPrimary

    val filled =
        when (state.phase) {
            BatchInstallPhase.DOWNLOADING -> state.progress

            BatchInstallPhase.WAITING_TO_INSTALL,
            BatchInstallPhase.INSTALLING,
            BatchInstallPhase.COMPLETED,
            -> 1f

            else -> 0f
        }
    val animatedFill by animateFloatAsState(
        targetValue = filled,
        animationSpec = tween(durationMillis = 320),
        label = "row-download-progress",
    )
    val percent =
        remember {
            NumberFormat.getPercentInstance().apply { maximumFractionDigits = 0 }
        }
    val label =
        when (state.phase) {
            BatchInstallPhase.QUEUED -> {
                stringResource(R.string.installed_state_queued)
            }

            BatchInstallPhase.PREPARING -> {
                stringResource(R.string.installed_state_preparing)
            }

            BatchInstallPhase.DOWNLOADING -> {
                percent.format(state.progress.coerceIn(0f, 0.99f).toDouble())
            }

            BatchInstallPhase.WAITING_TO_INSTALL -> {
                stringResource(R.string.installed_state_waiting)
            }

            BatchInstallPhase.INSTALLING -> {
                stringResource(R.string.installed_state_installing)
            }

            BatchInstallPhase.PENDING_CONFIRMATION -> {
                stringResource(R.string.pending_install)
            }

            BatchInstallPhase.ALREADY_RUNNING -> {
                stringResource(R.string.installed_state_waiting)
            }

            BatchInstallPhase.COMPLETED -> {
                stringResource(R.string.installed_state_done)
            }

            BatchInstallPhase.FAILED -> {
                stringResource(R.string.installed_state_failed)
            }

            BatchInstallPhase.CANCELLED -> {
                ""
            }
        }
    val icon =
        when (state.phase) {
            BatchInstallPhase.COMPLETED -> Icons.Filled.Check
            BatchInstallPhase.FAILED -> Icons.Filled.Refresh
            else -> null
        }
    val actionLabel =
        when {
            retry -> stringResource(R.string.installed_retry_update)
            onCancel != null -> stringResource(R.string.installed_cancel_download)
            else -> null
        }

    Box(
        modifier =
            Modifier
                .then(
                    if (onCancel != null) {
                        Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .clickable(
                                onClickLabel = actionLabel,
                                role = Role.Button,
                                onClick = onCancel,
                            )
                    } else {
                        Modifier
                    },
                ).semantics {
                    if (state.phase == BatchInstallPhase.DOWNLOADING) {
                        progressBarRangeInfo = ProgressBarRangeInfo(state.progress, 0f..1f)
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .widthIn(min = 90.dp)
                    .heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .background(baseBg),
            contentAlignment = Alignment.Center,
        ) {
            PillLabelRow(icon = icon, label = label, color = baseFg)
            if (!failed && animatedFill > 0f) {
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .clearAndSetSemantics {}
                            .drawWithContent {
                                clipRect(right = size.width * animatedFill.coerceIn(0f, 1f)) {
                                    drawRect(fillBg)
                                    this@drawWithContent.drawContent()
                                }
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    PillLabelRow(icon = icon, label = label, color = fillFg)
                }
            }
        }
    }
}

@Composable
private fun PillLabelRow(
    icon: ImageVector?,
    label: String,
    color: Color,
) {
    Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(14.dp),
            )
        }
        KomiText(
            text = label,
            role = KomiTextRole.Mono,
            color = color,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

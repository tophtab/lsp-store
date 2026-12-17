@file:OptIn(ExperimentalLayoutApi::class)

package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.ui.components.rememberRelativeTime
import io.github.tophtab.lspstore.ui.design.KomiInfoChip
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import io.github.tophtab.lspstore.ui.theme.LocalIsStarryTheme

/**
 * The hero card: soft tonal gradient with author handle, title (up to 2 lines
 * with ellipsis), summary, status pill and scope tags.
 */
@Composable
internal fun DetailHero(
    module: io.github.tophtab.lspstore.domain.model.Module,
    summary: String,
    scope: List<String>,
    collaborators: List<String>,
    pending: Boolean,
    updateAvailable: Boolean,
    latestVersion: ModuleVersion?,
    onOpenAuthor: (String) -> Unit,
) {
    val dark = LocalIsDarkTheme.current
    val starry = LocalIsStarryTheme.current
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val topColor = colors.surfaceContainerLow
    val bottomColor = if (starry) {
        colors.surfaceContainer
    } else {
        lerp(colors.surfaceContainerLow, colors.primaryContainer, if (dark) 0.24f else 0.35f)
    }
    val borderColor = if (starry) {
        colors.outlineVariant
    } else {
        colors.primary.copy(alpha = if (dark) 0.20f else 0.16f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
            .border(0.75.dp, borderColor, shape),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KomiText(
                    text = "@${module.contributor ?: "LSPosed"}",
                    role = KomiTextRole.Label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clickable(enabled = module.contributor != null) {
                            module.contributor?.let(onOpenAuthor)
                        },
                )
            }

            Spacer(Modifier.height(6.dp))

            KomiText(
                text = module.title,
                role = KomiTextRole.Display,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            module.lastPublishedAt?.let { updated ->
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Outlined.History,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    KomiText(
                        text = stringResource(
                            R.string.module_updated_relative,
                            rememberRelativeTime(updated),
                        ),
                        role = KomiTextRole.Label,
                        fontSize = 12.5.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            if (summary.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                KomiText(
                    text = summary,
                    role = KomiTextRole.Body,
                    fontSize = 14.sp,
                    color = colors.onSurfaceVariant,
                )
            }

            if (pending || updateAvailable) {
                Spacer(Modifier.height(12.dp))
                HeroStatusPill(
                    pending = pending,
                    latestVersion = latestVersion?.versionName,
                    latestCode = latestVersion?.versionCode,
                )
            }

            if (scope.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                KomiText(
                    text = stringResource(R.string.detail_scope),
                    role = KomiTextRole.Label,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    scope.forEach { KomiInfoChip(label = it) }
                }
            }

            if (collaborators.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                KomiText(
                    text = stringResource(R.string.detail_contributors),
                    role = KomiTextRole.Label,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    collaborators.take(8).forEach { collaborator ->
                        val isPrimary = collaborator.equals(module.contributor, ignoreCase = true)
                        KomiText(
                            text = collaborator,
                            role = KomiTextRole.Label,
                            color = if (isPrimary) colors.primary else colors.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = if (isPrimary) {
                                Modifier.clickable { onOpenAuthor(collaborator) }
                            } else {
                                Modifier
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Tonal status pill in the hero for states that need attention. */
@Composable
internal fun HeroStatusPill(
    pending: Boolean,
    latestVersion: String?,
    latestCode: Long?,
) {
    val label = if (pending) {
        stringResource(R.string.pending_install)
    } else {
        stringResource(
            R.string.detail_update_available,
            latestVersion ?: "?",
            latestCode ?: 0L,
        )
    }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        KomiText(
            text = label,
            role = KomiTextRole.Label,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

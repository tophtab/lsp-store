package io.github.tophtab.lspstore.ui.screens.detail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.device.ResolvedScopeTarget
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.model.isChineseLocale
import io.github.tophtab.lspstore.domain.model.resolveScopeName
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.rememberRelativeTime
import io.github.tophtab.lspstore.ui.design.ContentCopy
import io.github.tophtab.lspstore.ui.design.History
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiStarValue
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.compactCount
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import java.util.Locale

private const val SCOPE_COLLAPSED_LIMIT = 6

internal fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    toastMessage: String = context.getString(R.string.action_copied),
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

/**
 * The hero card: clean flat KomiSurface with author handle, title, copyable
 * package name, summary, version status pill, and a compact metadata strip.
 */
@Composable
internal fun DetailHero(
    module: Module,
    installed: InstalledModule?,
    summary: String,
    collaborators: List<String>,
    totalReleaseCount: Int,
    selectedAssetSize: Long?,
    pending: Boolean,
    updateAvailable: Boolean,
    latestVersion: ModuleVersion?,
    onOpenAuthor: (String) -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val otherCollaborators =
        remember(collaborators, module.contributor) {
            collaborators.filterNot { it.equals(module.contributor, ignoreCase = true) }.take(8)
        }
    val updatedRelative = rememberRelativeTime(module.lastPublishedAt)
    val hasMeta =
        module.stars > 0 || totalReleaseCount > 0 || (selectedAssetSize != null && selectedAssetSize > 0) || updatedRelative.isNotBlank()

    KomiSurface(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(18.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KomiText(
                    text = "@${module.contributor ?: "LSPosed"}",
                    role = KomiTextRole.BodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .then(
                                if (module.contributor != null) {
                                    Modifier
                                        .clip(MaterialTheme.shapes.extraSmall)
                                        .clickable(role = Role.Button) {
                                            module.contributor.let(onOpenAuthor)
                                        }
                                } else {
                                    Modifier
                                },
                            ),
                )
                if (installed != null && !updateAvailable && !pending) {
                    Surface(
                        shape = CircleShape,
                        color = colors.surfaceContainerHigh,
                        contentColor = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        val installedText =
                            listOfNotNull(
                                stringResource(R.string.label_installed),
                                installed.versionName?.takeIf { it.isNotBlank() },
                            ).joinToString(" ")
                        KomiText(
                            text = installedText,
                            role = KomiTextRole.LabelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            KomiText(
                text = module.title,
                role = KomiTextRole.DisplaySmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(4.dp))

            Row(
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.diagnostics_copy),
                        ) { copyToClipboard(context, module.title, module.packageName) }
                        .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                KomiText(
                    text = module.packageName,
                    role = KomiTextRole.MonoSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.size(12.dp),
                )
            }

            if (summary.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                KomiText(
                    text = summary,
                    role = KomiTextRole.Body,
                    color = colors.onSurfaceVariant,
                )
            }

            if (pending || updateAvailable) {
                Spacer(Modifier.height(11.dp))
                HeroStatusPill(
                    pending = pending,
                    installedVersion = installed?.versionName,
                    latestVersion = latestVersion?.versionName,
                    latestCode = latestVersion?.versionCode,
                )
            }

            if (hasMeta) {
                KomiDivider(
                    modifier = Modifier.padding(top = 12.dp, bottom = 10.dp),
                    color = colors.outlineVariant.copy(alpha = 0.65f),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (module.stars > 0) {
                        KomiStarValue(module.stars)
                    }
                    if (totalReleaseCount > 0) {
                        KomiText(
                            text = "${compactCount(totalReleaseCount)} ${stringResource(R.string.detail_stat_releases)}",
                            role = KomiTextRole.Label,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (selectedAssetSize != null && selectedAssetSize > 0L) {
                        KomiText(
                            text = formatByteSize(selectedAssetSize),
                            role = KomiTextRole.Label,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (updatedRelative.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Outlined.History,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(13.dp),
                            )
                            KomiText(
                                text = stringResource(R.string.module_updated_relative, updatedRelative),
                                role = KomiTextRole.Label,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (otherCollaborators.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                ) {
                    KomiText(
                        text = stringResource(R.string.detail_contributors),
                        role = KomiTextRole.LabelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    otherCollaborators.forEach { collaborator ->
                        KomiText(
                            text = collaborator,
                            role = KomiTextRole.Label,
                            color = colors.onSurfaceVariant,
                            fontWeight = FontWeight.Medium,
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
    installedVersion: String?,
    latestVersion: String?,
    latestCode: Long?,
) {
    val label =
        when {
            pending -> {
                stringResource(R.string.pending_install)
            }

            !installedVersion.isNullOrBlank() && !latestVersion.isNullOrBlank() -> {
                stringResource(R.string.installed_version_arrow, installedVersion, latestVersion)
            }

            else -> {
                stringResource(
                    R.string.detail_update_available,
                    latestVersion ?: "?",
                    latestCode ?: 0L,
                )
            }
        }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
            )
            KomiText(
                text = label,
                role = KomiTextRole.Label,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Collapsible scope section below the install controls. Installed target apps
 * are resolved to their device labels and lifted first with a subtle accent dot;
 * uninstalled targets fall back to friendly Chinese/English app names and then
 * to raw package names. Tap a friendly-named chip to reveal its raw package name
 * inline; long-press any chip to copy the raw package name.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScopeSection(scope: List<String>) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resolver = LocalAppContainer.current.scopeLabelResolver
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(scope) { mutableStateOf(false) }
    var revealedPackage by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    val initialResolved =
        remember(scope, configuration) {
            val locales = configuration.locales
            val isChinese = isChineseLocale(if (!locales.isEmpty) locales[0] else Locale.getDefault())
            scope.map { pkg ->
                ResolvedScopeTarget(
                    packageName = pkg,
                    label = resolveScopeName(pkg, installedLabel = null, isChineseLocale = isChinese),
                    installed = pkg == "android" || pkg == "system",
                )
            }
        }
    val resolved by produceState(
        initialValue = initialResolved,
        key1 = scope,
        key2 = configuration,
    ) {
        value = resolver.resolveDetailScope(scope)
    }
    val hasOverflow = resolved.size > SCOPE_COLLAPSED_LIMIT
    val visibleItems = if (expanded || !hasOverflow) resolved else resolved.take(SCOPE_COLLAPSED_LIMIT)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .animateContentSize(),
    ) {
        SectionHeading(
            title = "${stringResource(R.string.detail_scope)} (${scope.size})",
            modifier = Modifier.padding(bottom = 10.dp),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            visibleItems.forEach { item ->
                val isRevealed = item.hasFriendlyName && revealedPackage == item.packageName
                val chipText = if (isRevealed) "${item.label} · ${item.packageName}" else item.label
                val copiedMessage = stringResource(R.string.detail_scope_copied, item.packageName)
                val chipShape = MaterialTheme.shapes.extraSmall
                Surface(
                    shape = chipShape,
                    color = if (item.installed) colors.surfaceContainerLow else colors.surfaceContainerHigh,
                    contentColor = if (item.installed) colors.onSurface else colors.onSurfaceVariant,
                    border = if (item.installed) BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.25f)) else null,
                    modifier =
                        Modifier
                            .clip(chipShape)
                            .combinedClickable(
                                role = Role.Button,
                                onClick = {
                                    if (item.hasFriendlyName) {
                                        revealedPackage = if (isRevealed) null else item.packageName
                                    }
                                },
                                onLongClick = {
                                    copyToClipboard(
                                        context = context,
                                        label = item.label,
                                        text = item.packageName,
                                        toastMessage = copiedMessage,
                                    )
                                },
                            ),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        if (item.installed) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(5.5.dp)
                                        .clip(CircleShape)
                                        .background(colors.primary),
                            )
                        }
                        KomiText(
                            text = chipText,
                            role = KomiTextRole.LabelSmall,
                            color = if (item.installed) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (hasOverflow) {
                Surface(
                    onClick = { expanded = !expanded },
                    shape = MaterialTheme.shapes.extraSmall,
                    color = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ) {
                    KomiText(
                        text =
                            if (expanded) {
                                stringResource(R.string.show_less)
                            } else {
                                "+${resolved.size - SCOPE_COLLAPSED_LIMIT}"
                            },
                        role = KomiTextRole.LabelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onPrimaryContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

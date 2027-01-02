package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.variant.ScoredAsset
import io.github.tophtab.lspstore.ui.components.rememberRelativeTime
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSegmented
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.UnfoldMore
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.variant.variantTags

private val ChannelOrder =
    listOf(
        ReleaseChannel.STABLE,
        ReleaseChannel.PRE_RELEASE,
        ReleaseChannel.ALL,
    )

/**
 * Channel switcher above the resource picker: stable, pre-release and all.
 */
@Composable
internal fun ReleaseChannelRow(
    channel: ReleaseChannel,
    hasPreReleases: Boolean,
    onSelect: (ReleaseChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val segments =
        listOf(
            KomiSegment(stringResource(R.string.detail_stable)),
            KomiSegment(stringResource(R.string.detail_pre_releases), enabled = hasPreReleases),
            KomiSegment(stringResource(R.string.detail_all)),
        )
    KomiSegmented(
        segments = segments,
        selectedIndex = ChannelOrder.indexOf(channel).coerceAtLeast(0),
        onSelect = { index -> ChannelOrder.getOrNull(index)?.let(onSelect) },
        modifier = modifier.fillMaxWidth(),
    )
}

/** Equal-height resource and version dropdown pickers in the detail header. */
@Composable
internal fun VersionAssetPickerRow(
    selectedRelease: Release?,
    selectedAsset: ReleaseAsset?,
    selectedCandidate: ScoredAsset?,
    apkCount: Int,
    onOpenVersions: () -> Unit,
    onOpenAssets: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val recommendedLabel = stringResource(R.string.variant_recommended)
    val assetTitle =
        remember(selectedAsset, selectedCandidate, apkCount, recommendedLabel, configuration) {
            if (selectedAsset == null) {
                null
            } else {
                val tags = selectedCandidate?.let { context.variantTags(it.traits, it.meta) }.orEmpty()
                if (tags.isNotEmpty()) {
                    val base = tags.take(2).joinToString(" · ")
                    if (apkCount > 1 && selectedCandidate?.recommended == true) {
                        "$base · $recommendedLabel"
                    } else {
                        base
                    }
                } else {
                    selectedAsset.name
                }
            }
        }
    val assetSubtitle =
        selectedAsset?.let { asset ->
            when {
                asset.downloadCount > 0 -> {
                    pluralStringResource(
                        R.plurals.detail_downloads,
                        asset.downloadCount,
                        formatByteSize(asset.size),
                        asset.downloadCount,
                    )
                }

                asset.size > 0L -> {
                    formatByteSize(asset.size)
                }

                else -> {
                    null
                }
            }
        }
    val releaseSubtitle = rememberRelativeTime(selectedRelease?.publishedAt).takeIf { it.isNotBlank() }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PickerField(
            label = stringResource(R.string.variant_picker_title),
            value =
                assetTitle ?: if (apkCount > 0) {
                    stringResource(emptyAssetPickerLabelRes(apkCount), apkCount)
                } else {
                    stringResource(emptyAssetPickerLabelRes(apkCount))
                },
            subtitle = assetSubtitle,
            onClick = onOpenAssets,
            enabled = apkCount > 0,
            showChevron = shouldShowAssetPickerChevron(apkCount, selectedAsset != null),
            modifier =
                Modifier
                    .weight(0.62f)
                    .fillMaxHeight(),
        )
        PickerField(
            label = stringResource(R.string.detail_releases),
            value =
                selectedRelease?.version?.versionName ?: selectedRelease?.tagName
                    ?: stringResource(R.string.detail_no_releases),
            subtitle = releaseSubtitle,
            onClick = onOpenVersions,
            enabled = true,
            modifier =
                Modifier
                    .weight(0.38f)
                    .fillMaxHeight(),
        )
    }
}

@Composable
internal fun PickerField(
    label: String,
    value: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showChevron: Boolean = true,
) {
    KomiSurface(
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        onClick = if (enabled) onClick else null,
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 38.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                KomiText(
                    text = label,
                    role = KomiTextRole.LabelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                KomiText(
                    text = value,
                    role = KomiTextRole.Stamp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                subtitle?.let {
                    KomiText(
                        text = it,
                        role = KomiTextRole.LabelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.Filled.UnfoldMore,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

internal fun emptyAssetPickerLabelRes(apkCount: Int): Int = if (apkCount > 0) R.string.variant_field_choose else R.string.detail_no_apk

internal fun shouldShowAssetPickerChevron(
    apkCount: Int,
    hasSelectedAsset: Boolean,
): Boolean = apkCount > 1 || (apkCount > 0 && !hasSelectedAsset)

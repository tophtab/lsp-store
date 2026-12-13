package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.ui.design.KomiSegment
import io.github.tophtab.lspstore.ui.design.KomiSegmented
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

private val ChannelOrder = listOf(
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
    val segments = listOf(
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

/** Resource and version dropdown pickers in the detail header. */
@Composable
internal fun VersionAssetPickerRow(
    selectedRelease: Release?,
    selectedAsset: ReleaseAsset?,
    apkCount: Int,
    onOpenVersions: () -> Unit,
    onOpenAssets: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PickerField(
            label = stringResource(R.string.variant_picker_title),
            value = selectedAsset?.name ?: if (apkCount > 1) {
                stringResource(R.string.variant_field_choose, apkCount)
            } else {
                stringResource(R.string.detail_no_apk)
            },
            onClick = onOpenAssets,
            enabled = selectedRelease?.apkAssets?.isNotEmpty() == true,
            modifier = Modifier.weight(0.64f),
        )
        PickerField(
            label = stringResource(R.string.detail_releases),
            value = selectedRelease?.version?.versionName ?: selectedRelease?.tagName
                ?: stringResource(R.string.detail_no_releases),
            subtitle = selectedRelease?.name?.takeIf { it != selectedRelease.tagName },
            onClick = onOpenVersions,
            enabled = true,
            modifier = Modifier.weight(0.36f),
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
) {
    KomiSurface(
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        onClick = if (enabled) onClick else null,
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                KomiText(
                    text = label,
                    role = KomiTextRole.Label,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                KomiText(
                    text = value,
                    role = KomiTextRole.Stamp,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                subtitle?.let {
                    KomiText(
                        text = it,
                        role = KomiTextRole.Body,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Filled.UnfoldMore,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

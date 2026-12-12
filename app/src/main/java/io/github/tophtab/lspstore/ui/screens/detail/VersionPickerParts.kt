package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme

/**
 * Channel switcher above the resource picker: stable, pre-release and all,
 * styled consistently with [io.github.tophtab.lspstore.ui.design.KomiSegmented].
 */
@Composable
internal fun ReleaseChannelRow(
    channel: ReleaseChannel,
    hasPreReleases: Boolean,
    onSelect: (ReleaseChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackShape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelButton(
            label = stringResource(R.string.detail_stable),
            selected = channel == ReleaseChannel.STABLE,
            onClick = { onSelect(ReleaseChannel.STABLE) },
            modifier = Modifier.weight(1f),
        )
        ChannelButton(
            label = stringResource(R.string.detail_pre_releases),
            selected = channel == ReleaseChannel.PRE_RELEASE,
            enabled = hasPreReleases,
            onClick = { onSelect(ReleaseChannel.PRE_RELEASE) },
            modifier = Modifier.weight(1f),
        )
        ChannelButton(
            label = stringResource(R.string.detail_all),
            selected = channel == ReleaseChannel.ALL,
            onClick = { onSelect(ReleaseChannel.ALL) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ChannelButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val isDark = LocalIsDarkTheme.current
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(9.dp)
    val targetBg = when {
        !selected -> Color.Transparent
        isDark -> colors.primaryContainer
        else -> colors.surfaceContainerLowest
    }
    val targetFg = when {
        !enabled -> colors.onSurface.copy(alpha = 0.36f)
        !selected -> colors.onSurfaceVariant
        isDark -> colors.onPrimaryContainer
        else -> colors.primary
    }
    val bg by animateColorAsState(targetBg, tween(160), label = "channel-bg")
    val fg by animateColorAsState(targetFg, tween(160), label = "channel-fg")

    Surface(
        modifier = modifier,
        shape = shape,
        color = bg,
        shadowElevation = if (selected && !isDark) 1.dp else 0.dp,
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 8.dp, horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            KomiText(
                text = label,
                role = KomiTextRole.Label,
                color = fg,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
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

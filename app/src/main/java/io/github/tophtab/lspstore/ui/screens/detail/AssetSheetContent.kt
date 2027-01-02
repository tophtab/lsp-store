package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.variant.ScoredAsset
import io.github.tophtab.lspstore.domain.variant.VariantResolver
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.Smartphone
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.variant.variantCandidateText

@Composable
internal fun AssetSheetContent(
    candidates: List<ScoredAsset>,
    selectedAsset: ReleaseAsset?,
    isProbing: Boolean = false,
    onSelect: (ReleaseAsset) -> Unit,
) {
    val container = LocalAppContainer.current
    val device by container.deviceProfileFlow.collectAsStateWithLifecycle()
    val resolver = remember(device) { VariantResolver(device) }
    DetailPickerSheet(
        title = stringResource(R.string.variant_picker_title),
        items = candidates,
        key = { it.asset.name },
        emptyText = stringResource(R.string.detail_no_apk),
        header =
            if (isProbing) {
                {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        KomiText(
                            text = stringResource(R.string.variant_probing),
                            role = KomiTextRole.Label,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                null
            },
    ) { candidate ->
        AssetRow(
            candidate = candidate,
            resolver = resolver,
            isSelected = candidate.asset.name == selectedAsset?.name,
            onClick = { onSelect(candidate.asset) },
        )
    }
}

@Composable
internal fun AssetRow(
    candidate: ScoredAsset,
    resolver: VariantResolver,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val asset = candidate.asset
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val text = remember(candidate, resolver, configuration) { context.variantCandidateText(candidate, resolver) }
    val tags = text.tags
    val caption = text.recommendation
    DetailPickerRow(
        selected = isSelected,
        onClick = onClick,
        unselectedTrailing =
            if (candidate.recommended) {
                {
                    Icon(
                        imageVector = Icons.Filled.Smartphone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                null
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (candidate.recommended) {
                VersionBadge(stringResource(R.string.variant_recommended))
            }
        }
        KomiText(
            text = asset.name,
            role = KomiTextRole.Stamp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            color =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        KomiText(
            text =
                pluralStringResource(
                    R.plurals.detail_downloads,
                    asset.downloadCount,
                    formatByteSize(asset.size),
                    asset.downloadCount,
                ),
            role = KomiTextRole.Body,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tags != null) {
            KomiText(
                text = tags,
                role = KomiTextRole.Label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        caption?.let {
            KomiText(
                text = it,
                role = KomiTextRole.Label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

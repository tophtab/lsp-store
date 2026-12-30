package io.github.tophtab.lspstore.ui.screens.installed

import android.text.format.Formatter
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.variant.VariantResolver
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.RadioButtonChecked
import io.github.tophtab.lspstore.ui.design.RadioButtonUnchecked
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.variant.variantCandidateText

@Composable
internal fun VariantPickerDialog(
    picker: InstalledVariantPicker,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val container = LocalAppContainer.current
    val device by container.deviceProfileFlow.collectAsStateWithLifecycle()
    val resolver = remember(device) { VariantResolver(device) }
    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.installed_choose_variant),
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
        scrollable = false,
    ) {
        Column {
            KomiText(
                text = picker.title,
                role = KomiTextRole.BodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            KomiText(
                text = stringResource(R.string.variant_picker_subtitle),
                role = KomiTextRole.Label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            when {
                picker.isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                picker.error != null -> {
                    KomiText(
                        text = picker.error,
                        role = KomiTextRole.BodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                else -> {
                    val eligible = picker.candidates
                    val current =
                        picker.selectedAssetName
                            ?.takeIf { name -> eligible.any { it.asset.name == name } }
                    LazyColumn(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .selectableGroup(),
                    ) {
                        item {
                            VariantChoiceRow(
                                label = stringResource(R.string.installed_variant_auto),
                                subtitle = stringResource(R.string.installed_variant_auto_subtitle),
                                selected = current == null,
                                onClick = { onSelect(null) },
                            )
                        }
                        items(eligible, key = { it.asset.name }) { candidate ->
                            val text = remember(candidate, resolver, configuration) { context.variantCandidateText(candidate, resolver) }
                            val subtitle =
                                listOfNotNull(
                                    Formatter.formatShortFileSize(context, candidate.asset.size),
                                    text.tags,
                                    text.recommendation,
                                ).joinToString(" - ")
                            VariantChoiceRow(
                                label = candidate.asset.name,
                                subtitle = subtitle,
                                selected = current == candidate.asset.name,
                                badge =
                                    when {
                                        candidate.recommended -> {
                                            stringResource(R.string.variant_recommended)
                                        }

                                        else -> {
                                            null
                                        }
                                    },
                                onClick = { onSelect(candidate.asset.name) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VariantChoiceRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    badge: String? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint =
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            badge?.let {
                KomiText(
                    text = it,
                    role = KomiTextRole.LabelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            KomiText(
                text = label,
                role = KomiTextRole.Body,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
            )
            subtitle?.let {
                KomiText(
                    text = it,
                    role = KomiTextRole.LabelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

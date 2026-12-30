package io.github.tophtab.lspstore.ui.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

/**
 * Settings section heading: crisp accent label aligned with the group card.
 */
@Composable
fun KomiSettingsSectionHead(
    label: String,
    modifier: Modifier = Modifier,
) {
    KomiText(
        text = label,
        role = KomiTextRole.Label,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, top = 12.dp, bottom = 6.dp),
    )
}

@Composable
fun KomiSettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    KomiSurface(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(4.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun KomiSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    last: Boolean = false,
    enabled: Boolean = true,
) {
    KomiSettingsRowImpl(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        interactionModifier = if (onClick != null) {
            Modifier.clickable(enabled = enabled, onClick = onClick)
        } else {
            Modifier
        },
        showChevron = onClick != null && trailing == null,
        leading = leading,
        trailing = trailing,
        last = last,
        enabled = enabled,
    )
}

@Composable
private fun KomiSettingsRowImpl(
    title: String,
    modifier: Modifier,
    subtitle: String?,
    interactionModifier: Modifier,
    showChevron: Boolean,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    last: Boolean,
    enabled: Boolean,
) {
    val contentAlpha = if (enabled) 1f else 0.42f
    Column(modifier = modifier.fillMaxWidth()) {
        val rowModifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(interactionModifier)
            .padding(horizontal = 12.dp, vertical = 4.dp)
        Layout(
            modifier = rowModifier,
            content = {
                Box(modifier = Modifier.alpha(contentAlpha)) {
                    leading?.invoke()
                }
                Column(modifier = Modifier.alpha(contentAlpha)) {
                    KomiText(
                        text = title,
                        role = KomiTextRole.Body,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    subtitle?.let {
                        KomiText(
                            text = it,
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Box {
                    if (trailing != null) {
                        trailing()
                    } else if (showChevron) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp).alpha(contentAlpha),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        ) { (leadingMeasurable, titleMeasurable, trailingMeasurable), constraints ->
            val maxW = constraints.maxWidth
            val gapPx = 12.dp.roundToPx()
            val stackGapPx = 4.dp.roundToPx()
            val minTitlePx = 100.dp.roundToPx()
            val minContentHeightPx = 48.dp.roundToPx()
            val textExtraVerticalPadPx = 8.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val leadingPlaceable = if (leading != null) leadingMeasurable.measure(loose) else null
            val hasTrailing = trailing != null || showChevron
            val trailingPlaceable = if (hasTrailing) trailingMeasurable.measure(loose) else null
            val leadingSpace = if (leadingPlaceable != null) leadingPlaceable.width + gapPx else 0
            val trailingSpace = if (trailingPlaceable != null) trailingPlaceable.width + gapPx else 0
            val sideTitleMax = (maxW - leadingSpace - trailingSpace).coerceAtLeast(0)
            val neededTitlePx = minOf(minTitlePx, titleMeasurable.maxIntrinsicWidth(Int.MAX_VALUE))
            val stack = trailing != null && trailingPlaceable != null && sideTitleMax < neededTitlePx
            if (stack) {
                val titleMax = (maxW - leadingSpace).coerceAtLeast(0)
                val titlePlaceable = titleMeasurable.measure(
                    loose.copy(minWidth = titleMax, maxWidth = titleMax),
                )
                val topHeight = maxOf(leadingPlaceable?.height ?: 0, titlePlaceable.height)
                val totalHeight = textExtraVerticalPadPx + topHeight + stackGapPx + trailingPlaceable.height
                layout(maxW, totalHeight) {
                    leadingPlaceable?.placeRelative(
                        0,
                        textExtraVerticalPadPx + (topHeight - leadingPlaceable.height) / 2,
                    )
                    titlePlaceable.placeRelative(
                        leadingSpace,
                        textExtraVerticalPadPx + (topHeight - titlePlaceable.height) / 2,
                    )
                    trailingPlaceable.placeRelative(0, textExtraVerticalPadPx + topHeight + stackGapPx)
                }
            } else {
                val titlePlaceable = titleMeasurable.measure(
                    loose.copy(minWidth = sideTitleMax, maxWidth = sideTitleMax),
                )
                val textBlockHeight = maxOf(leadingPlaceable?.height ?: 0, titlePlaceable.height) +
                    textExtraVerticalPadPx * 2
                val totalHeight = maxOf(
                    minContentHeightPx,
                    textBlockHeight,
                    trailingPlaceable?.height ?: 0,
                )
                layout(maxW, totalHeight) {
                    leadingPlaceable?.placeRelative(0, (totalHeight - leadingPlaceable.height) / 2)
                    titlePlaceable.placeRelative(leadingSpace, (totalHeight - titlePlaceable.height) / 2)
                    trailingPlaceable?.placeRelative(
                        (maxW - trailingPlaceable.width).coerceAtLeast(0),
                        (totalHeight - trailingPlaceable.height) / 2,
                    )
                }
            }
        }
        if (!last) {
            KomiDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
fun KomiSettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    last: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    KomiSettingsRowImpl(
        title = title,
        subtitle = subtitle,
        interactionModifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        showChevron = false,
        leading = null,
        modifier = modifier,
        last = last,
        enabled = enabled,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onPrimary,
                    checkedTrackColor = colors.primary,
                    uncheckedThumbColor = colors.outline,
                    uncheckedTrackColor = colors.surfaceContainerHigh,
                    uncheckedBorderColor = colors.outline.copy(alpha = 0.65f),
                    disabledCheckedThumbColor = colors.onPrimary.copy(alpha = 0.6f),
                    disabledCheckedTrackColor = colors.primary.copy(alpha = 0.3f),
                    disabledUncheckedThumbColor = colors.outline.copy(alpha = 0.4f),
                    disabledUncheckedTrackColor = colors.surfaceContainerHigh.copy(alpha = 0.4f),
                    disabledUncheckedBorderColor = colors.outlineVariant.copy(alpha = 0.4f),
                ),
            )
        },
    )
}

/**
 * Row that reveals extra controls underneath (e.g. translation provider).
 * The chevron rotates smoothly while opening/closing.
 */
@Composable
fun KomiSettingsExpandableRow(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    last: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(180),
        label = "expand-chevron",
    )
    Column(modifier = modifier.fillMaxWidth()) {
        KomiSettingsRow(
            title = title,
            subtitle = subtitle,
            onClick = onToggle,
            last = true,
            trailing = {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(rotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                content = content,
            )
        }
        if (!last) {
            KomiDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
fun KomiConstrainedContent(
    modifier: Modifier = Modifier,
    maxWidth: Dp = 640.dp,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth()) {
            content()
        }
    }
}

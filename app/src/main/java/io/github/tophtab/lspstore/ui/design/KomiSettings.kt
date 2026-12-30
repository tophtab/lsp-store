package io.github.tophtab.lspstore.ui.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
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
        role = KomiTextRole.LabelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 6.dp, top = 12.dp, bottom = 6.dp)
                .semantics { heading() },
    )
}

@Composable
fun KomiSettingsGroup(
    modifier: Modifier = Modifier,
    selectableGroup: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    KomiSurface(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(4.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (selectableGroup) Modifier.selectableGroup() else Modifier),
            content = content,
        )
    }
}

@Composable
fun KomiSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    interactionModifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    last: Boolean = false,
    enabled: Boolean = true,
) {
    val contentAlpha = if (enabled) 1f else 0.42f
    Column(modifier = modifier.fillMaxWidth()) {
        val clickOrSemantics =
            when {
                interactionModifier != Modifier -> interactionModifier
                onClick != null -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else -> Modifier
            }
        val rowModifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .then(clickOrSemantics)
                .padding(horizontal = 12.dp, vertical = 12.dp)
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
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    subtitle?.let {
                        KomiText(
                            text = it,
                            role = KomiTextRole.BodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Box {
                    if (trailing != null) {
                        // The settings row already carries >= 56dp vertical padding/touch area;
                        // drop M3's 48dp touch-target inflation on Switch/TextButton so single-line
                        // rows match segmented rows (56dp) instead of bloating to 72dp.
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            trailing()
                        }
                    } else if (onClick != null) {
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
            val stackGapPx = 8.dp.roundToPx()
            val minTitlePx = 100.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val leadingPlaceable = if (leading != null) leadingMeasurable.measure(loose) else null
            val hasTrailing = trailing != null || onClick != null
            val trailingPlaceable = if (hasTrailing) trailingMeasurable.measure(loose) else null
            val leadingSpace = if (leadingPlaceable != null) leadingPlaceable.width + gapPx else 0
            val trailingSpace = if (trailingPlaceable != null) trailingPlaceable.width + gapPx else 0
            val sideTitleMax = (maxW - leadingSpace - trailingSpace).coerceAtLeast(0)
            val neededTitlePx = minOf(minTitlePx, titleMeasurable.maxIntrinsicWidth(Int.MAX_VALUE))
            val stack = trailing != null && trailingPlaceable != null && sideTitleMax < neededTitlePx
            if (stack) {
                val titleMax = (maxW - leadingSpace).coerceAtLeast(0)
                val titlePlaceable =
                    titleMeasurable.measure(
                        loose.copy(minWidth = titleMax, maxWidth = titleMax),
                    )
                val topHeight = maxOf(leadingPlaceable?.height ?: 0, titlePlaceable.height)
                val totalHeight = topHeight + stackGapPx + trailingPlaceable.height
                layout(maxW, totalHeight) {
                    leadingPlaceable?.placeRelative(0, (topHeight - leadingPlaceable.height) / 2)
                    titlePlaceable.placeRelative(leadingSpace, (topHeight - titlePlaceable.height) / 2)
                    trailingPlaceable.placeRelative(0, topHeight + stackGapPx)
                }
            } else {
                val titlePlaceable =
                    titleMeasurable.measure(
                        loose.copy(minWidth = sideTitleMax, maxWidth = sideTitleMax),
                    )
                val totalHeight =
                    maxOf(
                        leadingPlaceable?.height ?: 0,
                        titlePlaceable.height,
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
    KomiSettingsRow(
        title = title,
        subtitle = subtitle,
        interactionModifier =
            Modifier.toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        modifier = modifier,
        last = last,
        enabled = enabled,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors =
                    SwitchDefaults.colors(
                        checkedThumbColor = colors.onPrimary,
                        checkedTrackColor = colors.primary,
                        uncheckedThumbColor = colors.outline,
                        uncheckedTrackColor = colors.surfaceContainerHigh,
                        uncheckedBorderColor = colors.outline,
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
    val stateLabel =
        stringResource(
            if (expanded) R.string.a11y_state_expanded else R.string.a11y_state_collapsed,
        )
    Column(modifier = modifier.fillMaxWidth()) {
        KomiSettingsRow(
            title = title,
            subtitle = subtitle,
            interactionModifier =
                Modifier
                    .clickable(role = Role.Button, onClick = onToggle)
                    .semantics { stateDescription = stateLabel },
            last = true,
            trailing = {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(20.dp)
                            .rotate(rotation),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier =
                    Modifier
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

/**
 * Single-choice radio row inside a [KomiSettingsGroup] with `selectableGroup = true`.
 * The main row owns [Role.RadioButton] selection while any [trailingAction] remains
 * an independently focusable sibling.
 */
@Composable
fun KomiRadioRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    status: String? = null,
    statusError: Boolean = false,
    trailingAction: (@Composable () -> Unit)? = null,
    last: Boolean = false,
    enabled: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .clip(MaterialTheme.shapes.small)
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = onSelect,
                        ).padding(
                            start = 10.dp,
                            top = 10.dp,
                            bottom = 10.dp,
                            end = if (trailingAction != null) 6.dp else 10.dp,
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = selected,
                    onClick = null,
                    enabled = enabled,
                )
                Column(modifier = Modifier.weight(1f).padding(start = 12.dp, end = 6.dp)) {
                    KomiText(text = title, role = KomiTextRole.Body, maxLines = 1)
                    if (!subtitle.isNullOrBlank()) {
                        KomiText(
                            text = subtitle,
                            role = KomiTextRole.MonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
                status?.let {
                    KomiText(
                        text = it,
                        role = KomiTextRole.MonoSmall,
                        color =
                            if (statusError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                        maxLines = 1,
                    )
                }
            }
            if (trailingAction != null) {
                Box(modifier = Modifier.padding(end = 6.dp)) {
                    trailingAction()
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

package io.github.tophtab.lspstore.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import kotlin.math.roundToInt

data class KomiSegment(
    val label: String,
    val enabled: Boolean = true,
)

private val ThumbSpring = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 650f,
)

/**
 * Modern soft-track segmented control: segments sit inside a tonal track and a
 * single opaque thumb slides smoothly behind the labels so transitions never
 * fade through transparent black or expose elevation shadows.
 */
@Composable
fun KomiSegmented(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalIsDarkTheme.current
    val colors = MaterialTheme.colorScheme
    val thumbShape = RoundedCornerShape(9.dp)
    val thumbColor = if (isDark) colors.primaryContainer else colors.surfaceContainerLowest
    KomiSegmentedCore(
        segments = segments,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        equalWidth = true,
        requireSelection = true,
        enabled = true,
        onLongSelect = null,
        trackShape = RoundedCornerShape(12.dp),
        itemShape = thumbShape,
        trackPadding = 3.dp,
        gap = 3.dp,
        labelHorizontalPadding = 8.dp,
        labelVerticalPadding = 8.dp,
        fontSize = 13.sp,
        labelAnimMillis = 180,
        animLabelPrefix = "seg",
        labelColor = { selected, itemEnabled ->
            when {
                !itemEnabled -> colors.onSurface.copy(alpha = 0.36f)
                !selected -> colors.onSurfaceVariant
                isDark -> colors.onPrimaryContainer
                else -> colors.primary
            }
        },
        thumb = {
            Surface(
                shape = thumbShape,
                color = thumbColor,
                shadowElevation = if (isDark) 0.dp else 1.dp,
                border = if (isDark) {
                    null
                } else {
                    BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.55f))
                },
            ) {}
        },
    )
}

/**
 * Content-sized segmented control for settings rows. Wraps its labels inside a
 * soft pill track with a sliding opaque thumb.
 */
@Composable
fun KomiCompactSegmented(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongSelect: ((Int) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val itemShape = RoundedCornerShape(8.dp)
    KomiSegmentedCore(
        segments = segments,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        equalWidth = false,
        requireSelection = false,
        enabled = enabled,
        onLongSelect = onLongSelect,
        trackShape = RoundedCornerShape(10.dp),
        itemShape = itemShape,
        trackPadding = 2.dp,
        gap = 2.dp,
        labelHorizontalPadding = 9.dp,
        labelVerticalPadding = 6.dp,
        fontSize = 12.sp,
        labelAnimMillis = 160,
        animLabelPrefix = "compact-seg",
        labelColor = { selected, _ ->
            if (selected) colors.onPrimary else colors.onSurfaceVariant
        },
        thumb = {
            Box(
                modifier = Modifier
                    .clip(itemShape)
                    .background(colors.primary),
            )
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KomiSegmentedCore(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    equalWidth: Boolean,
    requireSelection: Boolean,
    enabled: Boolean,
    onLongSelect: ((Int) -> Unit)?,
    trackShape: RoundedCornerShape,
    itemShape: RoundedCornerShape,
    trackPadding: Dp,
    gap: Dp,
    labelHorizontalPadding: Dp,
    labelVerticalPadding: Dp,
    fontSize: TextUnit,
    labelAnimMillis: Int,
    animLabelPrefix: String,
    labelColor: (selected: Boolean, itemEnabled: Boolean) -> androidx.compose.ui.graphics.Color,
    thumb: @Composable () -> Unit,
) {
    if (segments.isEmpty()) return
    val hasSelection = requireSelection || selectedIndex in segments.indices
    val clampedIndex = selectedIndex.coerceIn(0, segments.lastIndex)
    val isDark = LocalIsDarkTheme.current
    val colors = MaterialTheme.colorScheme
    val pressBaseColor = colors.onSurface
    val thumbPosition = animateFloatAsState(
        targetValue = clampedIndex.toFloat(),
        animationSpec = ThumbSpring,
        label = "$animLabelPrefix-thumb",
    )

    val interactionSources = segments.indices.map { index ->
        key(index) { remember { MutableInteractionSource() } }
    }
    val pressedStates = interactionSources.mapIndexed { index, source ->
        key(index) { source.collectIsPressedAsState().value }
    }

    Layout(
        modifier = modifier
            .then(if (enabled) Modifier else Modifier.alpha(0.42f))
            .clip(trackShape)
            .background(colors.surfaceContainerHigh)
            .padding(trackPadding),
        contents = listOf(
            {
                segments.forEachIndexed { index, segment ->
                    key(index) {
                        val itemEnabled = enabled && segment.enabled
                        val selected = hasSelection && index == clampedIndex
                        val showPressTint = pressedStates[index] && itemEnabled && !selected
                        val pressAlpha = animateFloatAsState(
                            targetValue = if (showPressTint) (if (isDark) 0.08f else 0.06f) else 0f,
                            animationSpec = tween(90),
                            label = "$animLabelPrefix-press",
                        )
                        Box(
                            modifier = Modifier
                                .clip(itemShape)
                                .drawBehind {
                                    val alpha = pressAlpha.value
                                    if (alpha > 0f) {
                                        drawRect(pressBaseColor.copy(alpha = alpha))
                                    }
                                },
                        )
                    }
                }
            },
            thumb,
            {
                segments.forEachIndexed { index, segment ->
                    key(index) {
                        val itemEnabled = enabled && segment.enabled
                        val selected = hasSelection && index == clampedIndex
                        val pressed = pressedStates[index] && itemEnabled
                        val fg by animateColorAsState(
                            targetValue = labelColor(selected, itemEnabled),
                            animationSpec = tween(labelAnimMillis),
                            label = "$animLabelPrefix-fg",
                        )
                        val labelPressAlpha = animateFloatAsState(
                            targetValue = if (pressed) 0.72f else 1f,
                            animationSpec = tween(80),
                            label = "$animLabelPrefix-label-press",
                        )
                        val clickModifier = when {
                            !itemEnabled -> Modifier.semantics { this.selected = selected }
                            onLongSelect != null -> Modifier
                                .semantics { this.selected = selected }
                                .combinedClickable(
                                    interactionSource = interactionSources[index],
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(index) },
                                    onLongClick = { onLongSelect(index) },
                                )
                            else -> Modifier.selectable(
                                selected = selected,
                                enabled = true,
                                role = Role.Tab,
                                interactionSource = interactionSources[index],
                                indication = null,
                                onClick = { onSelect(index) },
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(itemShape)
                                .then(clickModifier)
                                .padding(horizontal = labelHorizontalPadding, vertical = labelVerticalPadding),
                            contentAlignment = Alignment.Center,
                        ) {
                            KomiText(
                                text = segment.label,
                                role = KomiTextRole.Label,
                                color = fg,
                                fontSize = fontSize,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.graphicsLayer { alpha = labelPressAlpha.value },
                            )
                        }
                    }
                }
            },
        ),
    ) { (pressMeasurables, thumbMeasurables, labelMeasurables), constraints ->
        val gapPx = gap.roundToPx()
        val count = labelMeasurables.size
        val slotStarts: IntArray
        val slotWidths: IntArray
        val labelPlaceables: List<Placeable>
        val totalWidth: Int
        val slotWidthFloat: Float

        if (equalWidth) {
            val totalGaps = gapPx * (count - 1)
            val desiredWidth = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                val maxIntrinsic = labelMeasurables.maxOfOrNull {
                    it.maxIntrinsicWidth(constraints.maxHeight)
                } ?: 0
                maxIntrinsic * count + totalGaps
            }
            totalWidth = desiredWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
            slotWidthFloat = (totalWidth - totalGaps).coerceAtLeast(0).toFloat() / count
            slotStarts = IntArray(count) { i -> (i * (slotWidthFloat + gapPx)).roundToInt() }
            slotWidths = IntArray(count) { i ->
                val end = ((i + 1) * slotWidthFloat + i * gapPx).roundToInt()
                (end - slotStarts[i]).coerceAtLeast(0)
            }
            labelPlaceables = labelMeasurables.mapIndexed { i, measurable ->
                measurable.measure(
                    Constraints(
                        minWidth = slotWidths[i],
                        maxWidth = slotWidths[i],
                        minHeight = constraints.minHeight,
                        maxHeight = constraints.maxHeight,
                    ),
                )
            }
        } else {
            slotStarts = IntArray(count)
            slotWidths = IntArray(count)
            val measured = ArrayList<Placeable>(count)
            var cursor = 0
            labelMeasurables.forEachIndexed { i, measurable ->
                if (i > 0) cursor += gapPx
                slotStarts[i] = cursor
                val remaining = if (constraints.hasBoundedWidth) {
                    (constraints.maxWidth - cursor).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
                val placeable = measurable.measure(
                    Constraints(
                        minWidth = 0,
                        maxWidth = remaining,
                        minHeight = constraints.minHeight,
                        maxHeight = constraints.maxHeight,
                    ),
                )
                measured.add(placeable)
                slotWidths[i] = placeable.width
                cursor += placeable.width
            }
            totalWidth = cursor.coerceIn(constraints.minWidth, constraints.maxWidth)
            slotWidthFloat = 0f
            labelPlaceables = measured
        }

        val rowHeight = (labelPlaceables.maxOfOrNull { it.height } ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)

        val pressPlaceables = pressMeasurables.mapIndexed { i, measurable ->
            measurable.measure(Constraints.fixed(slotWidths[i], rowHeight))
        }
        val pos = thumbPosition.value.coerceIn(0f, (count - 1).toFloat())
        val thumbX: Int
        val thumbWidth: Int
        if (equalWidth) {
            thumbWidth = slotWidthFloat.roundToInt().coerceAtLeast(0)
            val maxThumbX = (totalWidth - thumbWidth).coerceAtLeast(0)
            thumbX = (pos * (slotWidthFloat + gapPx)).roundToInt().coerceIn(0, maxThumbX)
        } else {
            val low = pos.toInt().coerceIn(0, count - 1)
            val high = (low + 1).coerceIn(0, count - 1)
            val fraction = pos - low
            thumbX = lerp(slotStarts[low], slotStarts[high], fraction)
            thumbWidth = if (hasSelection) {
                lerp(slotWidths[low], slotWidths[high], fraction).coerceAtLeast(0)
            } else {
                0
            }
        }
        val thumbPlaceable = thumbMeasurables.first().measure(
            Constraints.fixed(thumbWidth, rowHeight),
        )

        layout(totalWidth, rowHeight) {
            pressPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(x = slotStarts[i], y = 0)
            }
            if (hasSelection) {
                thumbPlaceable.placeRelative(x = thumbX, y = 0)
            }
            labelPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(
                    x = slotStarts[i],
                    y = (rowHeight - placeable.height) / 2,
                )
            }
        }
    }
}

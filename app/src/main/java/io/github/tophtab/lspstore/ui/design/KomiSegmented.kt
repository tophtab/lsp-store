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
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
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

private data class SegmentedStyle(
    val equalWidth: Boolean,
    val requireSelection: Boolean,
    val trackShape: RoundedCornerShape,
    val itemShape: RoundedCornerShape,
    val trackPadding: Dp,
    val gap: Dp,
    val labelHorizontalPadding: Dp,
    val labelVerticalPadding: Dp,
    val fontSize: TextUnit,
    val labelAnimMillis: Int,
    val animLabelPrefix: String,
    val labelColor: (selected: Boolean, itemEnabled: Boolean) -> Color,
)

/** Soft-track segmented control with a sliding opaque thumb. */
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
        enabled = true,
        onLongSelect = null,
        style = SegmentedStyle(
            equalWidth = true,
            requireSelection = true,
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
        ),
        thumb = {
            Surface(
                shape = thumbShape,
                color = thumbColor,
                shadowElevation = if (isDark) 0.dp else 1.dp,
                border = if (isDark) null else BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.55f)),
            ) {}
        },
    )
}

/** Content-sized segmented control for settings rows. */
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
        enabled = enabled,
        onLongSelect = onLongSelect,
        style = SegmentedStyle(
            equalWidth = false,
            requireSelection = false,
            trackShape = RoundedCornerShape(10.dp),
            itemShape = itemShape,
            trackPadding = 2.dp,
            gap = 2.dp,
            labelHorizontalPadding = 9.dp,
            labelVerticalPadding = 6.dp,
            fontSize = 12.sp,
            labelAnimMillis = 160,
            animLabelPrefix = "compact-seg",
            labelColor = { selected, _ -> if (selected) colors.onPrimary else colors.onSurfaceVariant },
        ),
        thumb = { Box(modifier = Modifier.clip(itemShape).background(colors.primary)) },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KomiSegmentedCore(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    onLongSelect: ((Int) -> Unit)?,
    style: SegmentedStyle,
    thumb: @Composable () -> Unit,
) {
    if (segments.isEmpty()) return
    val hasSelection = style.requireSelection || selectedIndex in segments.indices
    val clampedIndex = selectedIndex.coerceIn(0, segments.lastIndex)
    val isDark = LocalIsDarkTheme.current
    val colors = MaterialTheme.colorScheme
    val pressBaseColor = colors.onSurface
    val thumbPosition = animateFloatAsState(
        targetValue = clampedIndex.toFloat(),
        animationSpec = ThumbSpring,
        label = "${style.animLabelPrefix}-thumb",
    )

    val minInteractiveSize = LocalMinimumInteractiveComponentSize.current
    val minTouchDp = if (minInteractiveSize == Dp.Unspecified) 0.dp else minInteractiveSize.coerceAtLeast(0.dp)

    Layout(
        modifier = modifier
            .then(if (enabled) Modifier else Modifier.alpha(0.42f)),
        contents = listOf(
            {
                Box(
                    modifier = Modifier
                        .clip(style.trackShape)
                        .background(colors.surfaceContainerHigh),
                )
            },
            thumb,
            {
                segments.forEachIndexed { index, segment ->
                    key(index) {
                        val interactionSource = remember { MutableInteractionSource() }
                        val isPressed by interactionSource.collectIsPressedAsState()
                        val itemEnabled = enabled && segment.enabled
                        val selected = hasSelection && index == clampedIndex
                        val pressed = isPressed && itemEnabled
                        val pressAlpha = animateFloatAsState(
                            targetValue = if (pressed && !selected) (if (isDark) 0.08f else 0.06f) else 0f,
                            animationSpec = tween(90),
                            label = "${style.animLabelPrefix}-press",
                        )
                        val fg by animateColorAsState(
                            targetValue = style.labelColor(selected, itemEnabled),
                            animationSpec = tween(style.labelAnimMillis),
                            label = "${style.animLabelPrefix}-fg",
                        )
                        val labelPressAlpha = animateFloatAsState(
                            targetValue = if (pressed) 0.72f else 1f,
                            animationSpec = tween(80),
                            label = "${style.animLabelPrefix}-label-press",
                        )
                        val clickModifier = when {
                            !itemEnabled -> Modifier.semantics { this.selected = selected }
                            onLongSelect != null -> Modifier
                                .minimumInteractiveComponentSize()
                                .semantics { this.selected = selected }
                                .combinedClickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    role = Role.Tab,
                                    onClick = { onSelect(index) },
                                    onLongClick = { onLongSelect(index) },
                                )
                            else -> Modifier
                                .minimumInteractiveComponentSize()
                                .selectable(
                                    selected = selected,
                                    enabled = true,
                                    role = Role.Tab,
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = { onSelect(index) },
                                )
                        }
                        Box(
                            modifier = clickModifier,
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(style.itemShape)
                                    .drawBehind {
                                        val alpha = pressAlpha.value
                                        if (alpha > 0f) drawRect(pressBaseColor.copy(alpha = alpha))
                                    }
                                    .padding(horizontal = style.labelHorizontalPadding, vertical = style.labelVerticalPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                KomiText(
                                    text = segment.label,
                                    role = KomiTextRole.Label,
                                    color = fg,
                                    fontSize = style.fontSize,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.graphicsLayer { alpha = labelPressAlpha.value },
                                )
                            }
                        }
                    }
                }
            },
        ),
    ) { (trackMeasurables, thumbMeasurables, labelMeasurables), constraints ->
        val trackPadPx = style.trackPadding.roundToPx()
        val gapPx = style.gap.roundToPx()
        val minTouchPx = minTouchDp.roundToPx()
        val count = labelMeasurables.size
        val slotStarts = IntArray(count)
        val slotWidths = IntArray(count)
        val labelPlaceables: List<Placeable>
        val innerMaxWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - trackPadPx * 2).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val totalWidth: Int

        if (style.equalWidth) {
            val totalGaps = gapPx * (count - 1)
            val desiredWidth = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                val maxIntrinsic = labelMeasurables.maxOfOrNull {
                    maxOf(it.maxIntrinsicWidth(constraints.maxHeight), minTouchPx)
                } ?: 0
                maxIntrinsic * count + totalGaps + trackPadPx * 2
            }
            totalWidth = desiredWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
            val innerWidth = (totalWidth - trackPadPx * 2).coerceAtLeast(0)
            val slotWidthFloat = (innerWidth - totalGaps).coerceAtLeast(0).toFloat() / count
            for (i in 0 until count) {
                slotStarts[i] = trackPadPx + (i * (slotWidthFloat + gapPx)).roundToInt()
                val end = trackPadPx + ((i + 1) * slotWidthFloat + i * gapPx).roundToInt()
                slotWidths[i] = (end - slotStarts[i]).coerceAtLeast(0)
            }
            labelPlaceables = labelMeasurables.mapIndexed { i, measurable ->
                measurable.measure(
                    Constraints(slotWidths[i], slotWidths[i], constraints.minHeight, constraints.maxHeight),
                )
            }
        } else {
            val totalGaps = gapPx * (count - 1)
            val intrinsics = IntArray(count) { i ->
                maxOf(labelMeasurables[i].maxIntrinsicWidth(constraints.maxHeight), minTouchPx)
            }
            val desiredContent = intrinsics.sum()
            val maxContent = if (constraints.hasBoundedWidth) {
                (innerMaxWidth - totalGaps).coerceAtLeast(0)
            } else {
                desiredContent
            }
            val overflow = constraints.hasBoundedWidth && desiredContent > maxContent && desiredContent > 0
            var cursor = trackPadPx
            val maxRight = if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - trackPadPx).coerceAtLeast(trackPadPx)
            } else {
                Constraints.Infinity
            }
            labelPlaceables = labelMeasurables.mapIndexed { i, measurable ->
                if (i > 0) cursor += gapPx
                slotStarts[i] = cursor
                val slotMax = if (overflow) {
                    if (i == count - 1) {
                        (maxRight - cursor).coerceAtLeast(0)
                    } else {
                        ((intrinsics[i].toLong() * maxContent) / desiredContent).toInt().coerceAtLeast(0)
                    }
                } else if (constraints.hasBoundedWidth) {
                    (maxRight - cursor).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
                val placeable = measurable.measure(
                    Constraints(0, slotMax, constraints.minHeight, constraints.maxHeight),
                )
                slotWidths[i] = placeable.width
                cursor += placeable.width
                placeable
            }
            totalWidth = (cursor + trackPadPx).coerceIn(constraints.minWidth, constraints.maxWidth)
        }

        val estimatedVisualSlotHeight = (style.fontSize.toPx() * 1.4f).roundToInt() +
            style.labelVerticalPadding.roundToPx() * 2
        val measuredSlotHeight = labelPlaceables.maxOfOrNull { it.height } ?: 0
        val totalHeight = maxOf(
            measuredSlotHeight,
            estimatedVisualSlotHeight + trackPadPx * 2,
        ).coerceIn(constraints.minHeight, constraints.maxHeight)
        val visualSlotHeight = estimatedVisualSlotHeight.coerceAtMost((totalHeight - trackPadPx * 2).coerceAtLeast(0))
        val visualTrackHeight = (visualSlotHeight + trackPadPx * 2).coerceAtMost(totalHeight)
        val trackTop = (totalHeight - visualTrackHeight) / 2
        val thumbTop = (totalHeight - visualSlotHeight) / 2

        val pos = thumbPosition.value.coerceIn(0f, (count - 1).toFloat())
        val low = pos.toInt().coerceIn(0, count - 1)
        val high = (low + 1).coerceIn(0, count - 1)
        val fraction = pos - low
        val thumbX = lerp(slotStarts[low], slotStarts[high], fraction)
        val thumbWidth = if (hasSelection) lerp(slotWidths[low], slotWidths[high], fraction).coerceAtLeast(0) else 0
        val trackPlaceable = trackMeasurables.first().measure(Constraints.fixed(totalWidth, visualTrackHeight))
        val thumbPlaceable = thumbMeasurables.first().measure(Constraints.fixed(thumbWidth, visualSlotHeight))

        layout(totalWidth, totalHeight) {
            trackPlaceable.placeRelative(x = 0, y = trackTop)
            if (hasSelection) thumbPlaceable.placeRelative(x = thumbX, y = thumbTop)
            labelPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(x = slotStarts[i], y = (totalHeight - placeable.height) / 2)
            }
        }
    }
}

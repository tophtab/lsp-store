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
    if (segments.isEmpty()) return
    val clampedIndex = selectedIndex.coerceIn(0, segments.lastIndex)
    val isDark = LocalIsDarkTheme.current
    val trackShape = RoundedCornerShape(12.dp)
    val thumbShape = RoundedCornerShape(9.dp)
    val colors = MaterialTheme.colorScheme
    val thumbColor = if (isDark) colors.primaryContainer else colors.surfaceContainerLowest
    val pressBaseColor = colors.onSurface
    val thumbPosition = animateFloatAsState(
        targetValue = clampedIndex.toFloat(),
        animationSpec = ThumbSpring,
        label = "seg-thumb",
    )

    val interactionSources = segments.indices.map { index ->
        key(index) { remember { MutableInteractionSource() } }
    }
    val pressedStates = interactionSources.map { it.collectIsPressedAsState().value }

    Layout(
        modifier = modifier
            .clip(trackShape)
            .background(colors.surfaceContainerHigh)
            .padding(3.dp),
        contents = listOf(
            {
                segments.forEachIndexed { index, segment ->
                    val selected = index == clampedIndex
                    val showPressTint = pressedStates[index] && segment.enabled && !selected
                    val pressAlpha = animateFloatAsState(
                        targetValue = if (showPressTint) (if (isDark) 0.08f else 0.06f) else 0f,
                        animationSpec = tween(90),
                        label = "seg-press",
                    )
                    Box(
                        modifier = Modifier
                            .clip(thumbShape)
                            .drawBehind {
                                val alpha = pressAlpha.value
                                if (alpha > 0f) {
                                    drawRect(pressBaseColor.copy(alpha = alpha))
                                }
                            },
                    )
                }
            },
            {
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
            {
                segments.forEachIndexed { index, segment ->
                    val selected = index == clampedIndex
                    val pressed = pressedStates[index] && segment.enabled
                    val targetFg = when {
                        !segment.enabled -> colors.onSurface.copy(alpha = 0.36f)
                        !selected -> colors.onSurfaceVariant
                        isDark -> colors.onPrimaryContainer
                        else -> colors.primary
                    }
                    val fg by animateColorAsState(targetFg, tween(180), label = "seg-fg")
                    val labelPressAlpha = animateFloatAsState(
                        targetValue = if (pressed) 0.72f else 1f,
                        animationSpec = tween(80),
                        label = "seg-label-press",
                    )

                    Box(
                        modifier = Modifier
                            .clip(thumbShape)
                            .selectable(
                                selected = selected,
                                enabled = segment.enabled,
                                role = Role.Tab,
                                interactionSource = interactionSources[index],
                                indication = null,
                                onClick = { onSelect(index) },
                            )
                            .padding(vertical = 8.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        KomiText(
                            text = segment.label,
                            role = KomiTextRole.Label,
                            color = fg,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { alpha = labelPressAlpha.value },
                        )
                    }
                }
            },
        ),
    ) { (pressMeasurables, thumbMeasurables, labelMeasurables), constraints ->
        val gapPx = 3.dp.roundToPx()
        val count = labelMeasurables.size
        val totalGaps = gapPx * (count - 1)
        val desiredWidth = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            val maxIntrinsic = labelMeasurables.maxOfOrNull {
                it.maxIntrinsicWidth(constraints.maxHeight)
            } ?: 0
            maxIntrinsic * count + totalGaps
        }
        val totalWidth = desiredWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        val slotWidthFloat = (totalWidth - totalGaps).coerceAtLeast(0).toFloat() / count
        val slotStarts = IntArray(count) { i -> (i * (slotWidthFloat + gapPx)).roundToInt() }
        val slotWidths = IntArray(count) { i ->
            val end = ((i + 1) * slotWidthFloat + i * gapPx).roundToInt()
            (end - slotStarts[i]).coerceAtLeast(0)
        }

        val labelPlaceables = labelMeasurables.mapIndexed { i, measurable ->
            measurable.measure(
                Constraints(
                    minWidth = slotWidths[i],
                    maxWidth = slotWidths[i],
                    minHeight = constraints.minHeight,
                    maxHeight = constraints.maxHeight,
                ),
            )
        }
        val rowHeight = (labelPlaceables.maxOfOrNull { it.height } ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)

        val pressPlaceables = pressMeasurables.mapIndexed { i, measurable ->
            measurable.measure(Constraints.fixed(slotWidths[i], rowHeight))
        }
        val thumbWidth = slotWidthFloat.roundToInt().coerceAtLeast(0)
        val thumbPlaceable = thumbMeasurables.first().measure(
            Constraints.fixed(thumbWidth, rowHeight),
        )

        layout(totalWidth, rowHeight) {
            pressPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(x = slotStarts[i], y = 0)
            }
            val pos = thumbPosition.value.coerceIn(0f, (count - 1).toFloat())
            val maxThumbX = (totalWidth - thumbWidth).coerceAtLeast(0)
            val thumbX = (pos * (slotWidthFloat + gapPx)).roundToInt().coerceIn(0, maxThumbX)
            thumbPlaceable.placeRelative(x = thumbX, y = 0)
            labelPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(
                    x = slotStarts[i],
                    y = (rowHeight - placeable.height) / 2,
                )
            }
        }
    }
}

/**
 * Content-sized segmented control for settings rows. Wraps its labels inside a
 * soft pill track with a sliding opaque thumb.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KomiCompactSegmented(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongSelect: ((Int) -> Unit)? = null,
) {
    if (segments.isEmpty()) return
    val hasSelection = selectedIndex in segments.indices
    val clampedIndex = selectedIndex.coerceIn(0, segments.lastIndex)
    val isDark = LocalIsDarkTheme.current
    val trackShape = RoundedCornerShape(10.dp)
    val itemShape = RoundedCornerShape(8.dp)
    val colors = MaterialTheme.colorScheme
    val pressBaseColor = colors.onSurface
    val thumbPosition = animateFloatAsState(
        targetValue = clampedIndex.toFloat(),
        animationSpec = ThumbSpring,
        label = "compact-seg-thumb",
    )

    val interactionSources = segments.indices.map { index ->
        key(index) { remember { MutableInteractionSource() } }
    }
    val pressedStates = interactionSources.map { it.collectIsPressedAsState().value }

    Layout(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .clip(trackShape)
            .background(colors.surfaceContainerHigh)
            .padding(2.dp),
        contents = listOf(
            {
                segments.forEachIndexed { index, segment ->
                    val itemEnabled = enabled && segment.enabled
                    val selected = hasSelection && index == clampedIndex
                    val showPressTint = pressedStates[index] && itemEnabled && !selected
                    val pressAlpha = animateFloatAsState(
                        targetValue = if (showPressTint) (if (isDark) 0.08f else 0.06f) else 0f,
                        animationSpec = tween(90),
                        label = "compact-seg-press",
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
            },
            {
                Box(
                    modifier = Modifier
                        .clip(itemShape)
                        .background(colors.primary),
                )
            },
            {
                segments.forEachIndexed { index, segment ->
                    val itemEnabled = enabled && segment.enabled
                    val selected = hasSelection && index == clampedIndex
                    val pressed = pressedStates[index] && itemEnabled
                    val fg by animateColorAsState(
                        targetValue = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                        animationSpec = tween(160),
                        label = "compact-seg-fg",
                    )
                    val labelPressAlpha = animateFloatAsState(
                        targetValue = if (pressed) 0.72f else 1f,
                        animationSpec = tween(80),
                        label = "compact-seg-label-press",
                    )
                    Box(
                        modifier = Modifier
                            .clip(itemShape)
                            .semantics { this.selected = selected }
                            .then(
                                if (!itemEnabled) {
                                    Modifier
                                } else if (onLongSelect != null) {
                                    Modifier.combinedClickable(
                                        interactionSource = interactionSources[index],
                                        indication = null,
                                        role = Role.Tab,
                                        onClick = { onSelect(index) },
                                        onLongClick = { onLongSelect(index) },
                                    )
                                } else {
                                    Modifier.selectable(
                                        selected = selected,
                                        role = Role.Tab,
                                        interactionSource = interactionSources[index],
                                        indication = null,
                                        onClick = { onSelect(index) },
                                    )
                                },
                            )
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        KomiText(
                            text = segment.label,
                            role = KomiTextRole.Label,
                            color = fg,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { alpha = labelPressAlpha.value },
                        )
                    }
                }
            },
        ),
    ) { (pressMeasurables, thumbMeasurables, labelMeasurables), constraints ->
        val gapPx = 2.dp.roundToPx()
        val count = labelMeasurables.size
        val slotStarts = IntArray(count)
        val slotWidths = IntArray(count)
        val labelPlaceables = ArrayList<Placeable>(count)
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
            labelPlaceables.add(placeable)
            slotWidths[i] = placeable.width
            cursor += placeable.width
        }
        val totalWidth = cursor.coerceIn(constraints.minWidth, constraints.maxWidth)
        val rowHeight = (labelPlaceables.maxOfOrNull { it.height } ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)

        val pressPlaceables = pressMeasurables.mapIndexed { i, measurable ->
            measurable.measure(Constraints.fixed(slotWidths[i], rowHeight))
        }
        val pos = thumbPosition.value.coerceIn(0f, (count - 1).toFloat())
        val low = pos.toInt().coerceIn(0, count - 1)
        val high = (low + 1).coerceIn(0, count - 1)
        val fraction = pos - low
        val thumbX = lerp(slotStarts[low], slotStarts[high], fraction)
        val thumbWidth = if (hasSelection) {
            lerp(slotWidths[low], slotWidths[high], fraction).coerceAtLeast(0)
        } else {
            0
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

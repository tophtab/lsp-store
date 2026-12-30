package io.github.tophtab.lspstore.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme
import io.github.tophtab.lspstore.ui.theme.LocalKomiType
import kotlin.math.roundToInt

data class KomiSegment(
    val label: String,
    val enabled: Boolean = true,
)

private val ThumbSpring =
    spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 650f,
    )

private fun CornerSize.insetBy(inset: Dp): CornerSize =
    object : CornerSize {
        override fun toPx(
            shapeSize: androidx.compose.ui.geometry.Size,
            density: androidx.compose.ui.unit.Density,
        ): Float = (this@insetBy.toPx(shapeSize, density) - with(density) { inset.toPx() }).coerceAtLeast(0f)
    }

private fun CornerBasedShape.insetBy(inset: Dp): Shape =
    copy(
        topStart = topStart.insetBy(inset),
        topEnd = topEnd.insetBy(inset),
        bottomEnd = bottomEnd.insetBy(inset),
        bottomStart = bottomStart.insetBy(inset),
    )

private data class SegmentedStyle(
    val equalWidth: Boolean,
    val requireSelection: Boolean,
    val trackShape: Shape,
    val itemShape: Shape,
    val trackPadding: Dp,
    val gap: Dp,
    val labelHorizontalPadding: Dp,
    val labelVerticalPadding: Dp,
    val visualPillHeight: Dp,
    val textRole: KomiTextRole,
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
    val trackPadding = 3.dp
    val trackShape = MaterialTheme.shapes.small
    val thumbShape = remember(trackShape, trackPadding) { trackShape.insetBy(trackPadding) }
    val thumbColor = if (isDark) colors.primaryContainer else colors.surfaceContainerLowest
    KomiSegmentedCore(
        segments = segments,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        enabled = true,
        onLongSelect = null,
        onLongClickLabel = null,
        style =
            SegmentedStyle(
                equalWidth = true,
                requireSelection = true,
                trackShape = trackShape,
                itemShape = thumbShape,
                trackPadding = trackPadding,
                gap = 3.dp,
                labelHorizontalPadding = 8.dp,
                labelVerticalPadding = 8.dp,
                visualPillHeight = 34.dp,
                textRole = KomiTextRole.LabelLarge,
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
    onLongClickLabel: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val trackPadding = 2.dp
    val trackShape = MaterialTheme.shapes.small
    val itemShape = remember(trackShape, trackPadding) { trackShape.insetBy(trackPadding) }
    KomiSegmentedCore(
        segments = segments,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        enabled = enabled,
        onLongSelect = onLongSelect,
        onLongClickLabel = onLongClickLabel,
        style =
            SegmentedStyle(
                equalWidth = false,
                requireSelection = false,
                trackShape = trackShape,
                itemShape = itemShape,
                trackPadding = trackPadding,
                gap = 2.dp,
                labelHorizontalPadding = 9.dp,
                labelVerticalPadding = 6.dp,
                visualPillHeight = 28.dp,
                textRole = KomiTextRole.Label,
                labelAnimMillis = 160,
                animLabelPrefix = "compact-seg",
                labelColor = { selected, itemEnabled ->
                    when {
                        !itemEnabled && enabled -> colors.onSurface.copy(alpha = 0.36f)
                        selected -> colors.onPrimary
                        else -> colors.onSurfaceVariant
                    }
                },
            ),
        thumb = { Box(modifier = Modifier.clip(itemShape).background(colors.primary)) },
    )
}

@Composable
private fun KomiSegmentedCore(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    onLongSelect: ((Int) -> Unit)?,
    onLongClickLabel: String?,
    style: SegmentedStyle,
    thumb: @Composable () -> Unit,
) {
    if (segments.isEmpty()) return
    val hasSelection = style.requireSelection || selectedIndex in segments.indices
    val clampedIndex = selectedIndex.coerceIn(0, segments.lastIndex)
    val colors = MaterialTheme.colorScheme
    val indication = LocalIndication.current
    val textFontSize = LocalKomiType.current.styleFor(style.textRole, MaterialTheme.typography).fontSize
    val thumbPosition =
        animateFloatAsState(
            targetValue = clampedIndex.toFloat(),
            animationSpec = ThumbSpring,
            label = "${style.animLabelPrefix}-thumb",
        )

    Layout(
        modifier =
            modifier
                .then(if (enabled) Modifier else Modifier.alpha(0.42f))
                .selectableGroup(),
        contents =
            listOf(
                { Box(modifier = Modifier.clip(style.trackShape).background(colors.surfaceContainerHigh)) },
                thumb,
                {
                    segments.forEachIndexed { index, segment ->
                        key(index) {
                            val interactionSource = remember { MutableInteractionSource() }
                            val itemEnabled = enabled && segment.enabled
                            val selected = hasSelection && index == clampedIndex
                            val fg by animateColorAsState(
                                targetValue = style.labelColor(selected, itemEnabled),
                                animationSpec = tween(style.labelAnimMillis),
                                label = "${style.animLabelPrefix}-fg",
                            )
                            val clickModifier =
                                if (onLongSelect != null) {
                                    Modifier
                                        .semantics { this.selected = selected }
                                        .combinedClickable(
                                            interactionSource = interactionSource,
                                            indication = indication,
                                            enabled = itemEnabled,
                                            role = Role.Tab,
                                            onLongClickLabel = onLongClickLabel,
                                            onClick = { onSelect(index) },
                                            onLongClick = { onLongSelect(index) },
                                        )
                                } else {
                                    Modifier.selectable(
                                        selected = selected,
                                        enabled = itemEnabled,
                                        role = Role.Tab,
                                        interactionSource = interactionSource,
                                        indication = indication,
                                        onClick = { onSelect(index) },
                                    )
                                }
                            CompositionLocalProvider(LocalContentColor provides fg) {
                                Box(
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(style.itemShape)
                                            .then(clickModifier),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .then(if (style.equalWidth) Modifier.fillMaxWidth() else Modifier)
                                                .padding(horizontal = style.labelHorizontalPadding, vertical = style.labelVerticalPadding),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        KomiText(
                                            text = segment.label,
                                            role = style.textRole,
                                            color = fg,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            ),
    ) { (trackMeasurables, thumbMeasurables, labelMeasurables), constraints ->
        val trackPadPx = style.trackPadding.roundToPx()
        val gapPx = style.gap.roundToPx()
        val minTouchPx = 48.dp.roundToPx()
        val count = labelMeasurables.size
        val slotStarts = IntArray(count)
        val slotWidths = IntArray(count)
        val innerMaxWidth =
            if (constraints.hasBoundedWidth) {
                (constraints.maxWidth - trackPadPx * 2).coerceAtLeast(0)
            } else {
                Constraints.Infinity
            }
        val innerMinWidth = (constraints.minWidth - trackPadPx * 2).coerceAtLeast(0)
        val labelPlaceables: List<Placeable>
        val innerTotalWidth: Int

        val visualPillHeightPx =
            maxOf(
                style.visualPillHeight.roundToPx(),
                (textFontSize.toPx() * 1.4f).roundToInt() + (style.labelVerticalPadding * 2).roundToPx(),
            )
        val visualTrackHeightPx = visualPillHeightPx + trackPadPx * 2
        val rowHeight =
            maxOf(visualTrackHeightPx, minTouchPx)
                .coerceIn(constraints.minHeight, constraints.maxHeight)

        if (style.equalWidth) {
            val totalGaps = gapPx * (count - 1)
            val desiredWidth =
                if (constraints.hasBoundedWidth) {
                    innerMaxWidth
                } else {
                    val maxIntrinsic = labelMeasurables.maxOfOrNull { it.maxIntrinsicWidth(rowHeight) } ?: 0
                    maxIntrinsic * count + totalGaps
                }
            innerTotalWidth = desiredWidth.coerceIn(innerMinWidth, innerMaxWidth)
            val slotWidthFloat = (innerTotalWidth - totalGaps).coerceAtLeast(0).toFloat() / count
            for (i in 0 until count) {
                slotStarts[i] = (i * (slotWidthFloat + gapPx)).roundToInt()
                val end = ((i + 1) * slotWidthFloat + i * gapPx).roundToInt()
                slotWidths[i] = (end - slotStarts[i]).coerceAtLeast(0)
            }
            labelPlaceables =
                labelMeasurables.mapIndexed { i, measurable ->
                    measurable.measure(
                        Constraints(slotWidths[i], slotWidths[i], rowHeight, rowHeight),
                    )
                }
        } else {
            val totalGaps = gapPx * (count - 1)
            val intrinsics =
                IntArray(count) { i ->
                    labelMeasurables[i].maxIntrinsicWidth(rowHeight)
                }
            val desiredContent = intrinsics.sum()
            val maxContent =
                if (constraints.hasBoundedWidth) {
                    (innerMaxWidth - totalGaps).coerceAtLeast(0)
                } else {
                    desiredContent
                }
            val overflow = constraints.hasBoundedWidth && desiredContent > maxContent && desiredContent > 0
            var cursor = 0
            labelPlaceables =
                labelMeasurables.mapIndexed { i, measurable ->
                    if (i > 0) cursor += gapPx
                    slotStarts[i] = cursor
                    val slotMax =
                        if (overflow) {
                            if (i == count - 1) {
                                (innerMaxWidth - cursor).coerceAtLeast(0)
                            } else {
                                ((intrinsics[i].toLong() * maxContent) / desiredContent).toInt().coerceAtLeast(0)
                            }
                        } else if (constraints.hasBoundedWidth) {
                            (innerMaxWidth - cursor).coerceAtLeast(0)
                        } else {
                            Constraints.Infinity
                        }
                    val placeable =
                        measurable.measure(
                            Constraints(0, slotMax, rowHeight, rowHeight),
                        )
                    slotWidths[i] = placeable.width
                    cursor += placeable.width
                    placeable
                }
            innerTotalWidth = cursor.coerceIn(innerMinWidth, innerMaxWidth)
        }

        val totalWidth =
            (innerTotalWidth + trackPadPx * 2)
                .coerceIn(constraints.minWidth, constraints.maxWidth)
        val pos = thumbPosition.value.coerceIn(0f, (count - 1).toFloat())
        val low = pos.toInt().coerceIn(0, count - 1)
        val high = (low + 1).coerceIn(0, count - 1)
        val fraction = pos - low
        val thumbX = trackPadPx + lerp(slotStarts[low], slotStarts[high], fraction)
        val thumbWidth = if (hasSelection) lerp(slotWidths[low], slotWidths[high], fraction).coerceAtLeast(0) else 0
        val trackHeight = visualTrackHeightPx.coerceAtMost(rowHeight)
        val pillHeight = visualPillHeightPx.coerceAtMost(rowHeight)
        val trackPlaceable = trackMeasurables.first().measure(Constraints.fixed(totalWidth, trackHeight))
        val thumbPlaceable = thumbMeasurables.first().measure(Constraints.fixed(thumbWidth, pillHeight))

        layout(totalWidth, rowHeight) {
            trackPlaceable.placeRelative(x = 0, y = (rowHeight - trackHeight) / 2)
            if (hasSelection) thumbPlaceable.placeRelative(x = thumbX, y = (rowHeight - pillHeight) / 2)
            labelPlaceables.forEachIndexed { i, placeable ->
                placeable.placeRelative(x = trackPadPx + slotStarts[i], y = (rowHeight - placeable.height) / 2)
            }
        }
    }
}

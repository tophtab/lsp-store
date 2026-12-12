package io.github.tophtab.lspstore.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme

data class KomiSegment(val label: String)

/**
 * Modern soft-track segmented control: segments sit inside a tonal track and
 * the active segment lifts cleanly without harsh outer outlines.
 */
@Composable
fun KomiSegmented(
    segments: List<KomiSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (segments.isEmpty()) return
    val isDark = LocalIsDarkTheme.current
    val trackShape = RoundedCornerShape(12.dp)
    val thumbShape = RoundedCornerShape(9.dp)
    val colors = MaterialTheme.colorScheme

    Row(
        modifier = modifier
            .clip(trackShape)
            .background(colors.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            val selected = index == selectedIndex
            val targetBg = when {
                !selected -> Color.Transparent
                isDark -> colors.primaryContainer
                else -> colors.surfaceContainerLowest
            }
            val targetFg = when {
                !selected -> colors.onSurfaceVariant
                isDark -> colors.onPrimaryContainer
                else -> colors.primary
            }
            val bg by animateColorAsState(targetBg, tween(160), label = "seg-bg")
            val fg by animateColorAsState(targetFg, tween(160), label = "seg-fg")

            Surface(
                modifier = Modifier.weight(1f),
                shape = thumbShape,
                color = bg,
                shadowElevation = if (selected && !isDark) 1.dp else 0.dp,
            ) {
                Box(
                    modifier = Modifier
                        .clip(thumbShape)
                        .clickable { onSelect(index) }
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
                    )
                }
            }
        }
    }
}

/**
 * Content-sized segmented control for settings rows. Wraps its labels inside a
 * soft pill track without heavy outlines.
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
    val trackShape = RoundedCornerShape(10.dp)
    val itemShape = RoundedCornerShape(8.dp)
    val colors = MaterialTheme.colorScheme

    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .clip(trackShape)
            .background(colors.surfaceContainerHigh)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            val selected = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) colors.primary else Color.Transparent,
                animationSpec = tween(150),
                label = "compact-seg-bg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                animationSpec = tween(150),
                label = "compact-seg-fg",
            )
            Box(
                modifier = Modifier
                    .clip(itemShape)
                    .background(bg)
                    .then(
                        if (!enabled) {
                            Modifier
                        } else if (onLongSelect != null) {
                            Modifier.combinedClickable(
                                onClick = { onSelect(index) },
                                onLongClick = { onLongSelect(index) },
                            )
                        } else {
                            Modifier.clickable { onSelect(index) }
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
                )
            }
        }
    }
}

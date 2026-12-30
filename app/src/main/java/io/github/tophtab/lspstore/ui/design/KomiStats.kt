package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

@Composable
fun KomiStat(
    icon: ImageVector,
    value: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    iconTint: Color = tint,
    contentDescription: String? = null,
) {
    Row(
        modifier =
            modifier.then(
                if (contentDescription != null) {
                    Modifier.clearAndSetSemantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = iconTint,
        )
        KomiText(
            text = value,
            role = KomiTextRole.BodySmall,
            color = tint,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun KomiDiamond(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier
                .size(4.dp)
                .rotate(45f)
                .background(MaterialTheme.colorScheme.onSurfaceVariant),
    )
}

@Composable
fun KomiStarValue(
    stars: Int,
    modifier: Modifier = Modifier,
) {
    if (stars <= 0) return
    val formatted = compactCount(stars)
    KomiStat(
        icon = Icons.Filled.Star,
        value = formatted,
        modifier = modifier,
        iconTint = MaterialTheme.colorScheme.primary,
        contentDescription = stringResource(R.string.a11y_stars_count, formatted),
    )
}

fun compactCount(value: Int): String =
    when {
        value >= 1_000_000 -> "${(value / 100_000) / 10.0}M"
        value >= 1_000 -> "${(value / 100) / 10.0}k"
        else -> value.toString()
    }

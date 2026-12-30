package io.github.tophtab.lspstore.ui.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalKomiType

/**
 * Text primitive with komi's type roles. Prefer this over raw Material [Text]
 * so headings, labels and mono values keep the same scale everywhere.
 */
@Composable
fun KomiText(
    text: String,
    modifier: Modifier = Modifier,
    role: KomiTextRole = KomiTextRole.Body,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = if (maxLines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip,
    textAlign: TextAlign? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
) {
    val type = LocalKomiType.current
    var style = type.styleFor(role, MaterialTheme.typography)
    if (fontSize.isSpecified) {
        val scaledLineHeight =
            if (style.fontSize.isSpecified && style.lineHeight.isSpecified && style.fontSize.value > 0f) {
                (style.lineHeight.value * (fontSize.value / style.fontSize.value)).sp
            } else {
                style.lineHeight
            }
        style = style.copy(fontSize = fontSize, lineHeight = scaledLineHeight)
    }
    if (fontWeight != null) style = style.copy(fontWeight = fontWeight)
    Text(
        text = text,
        modifier = modifier,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
        style = style,
    )
}

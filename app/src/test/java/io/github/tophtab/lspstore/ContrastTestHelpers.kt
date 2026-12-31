package io.github.tophtab.lspstore

import androidx.compose.ui.graphics.Color
import kotlin.math.pow

internal fun relativeLuminance(color: Color): Double {
    fun linear(c: Float): Double {
        val d = c.toDouble()
        return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
}

internal fun contrastRatio(
    fg: Color,
    bg: Color,
    base: Color? = null,
): Double {
    val resolvedBg = if (base != null) compositeOver(bg, base) else bg
    val resolvedFg = compositeOver(fg, resolvedBg)
    val l1 = relativeLuminance(resolvedFg)
    val l2 = relativeLuminance(resolvedBg)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

private fun compositeOver(
    fg: Color,
    bg: Color,
): Color {
    val outA = fg.alpha + bg.alpha * (1f - fg.alpha)
    if (outA <= 0f) return Color.Transparent
    return Color(
        red = (fg.red * fg.alpha + bg.red * bg.alpha * (1f - fg.alpha)) / outA,
        green = (fg.green * fg.alpha + bg.green * bg.alpha * (1f - fg.alpha)) / outA,
        blue = (fg.blue * fg.alpha + bg.blue * bg.alpha * (1f - fg.alpha)) / outA,
        alpha = outA,
    )
}

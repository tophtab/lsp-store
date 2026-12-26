package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.design.ExpandLess
import io.github.tophtab.lspstore.ui.design.ExpandMore
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme

internal data class AiBodyLine(
    val text: String,
    val isBullet: Boolean,
)

internal data class AiBodySection(
    val heading: String?,
    val lines: List<AiBodyLine>,
)

private val AI_SECTION_HEADER = Regex("^【([^】]+)】(.*)$")
private val AI_BULLET_PREFIX = Regex("^(?:[·•]|[-*]\\s+)\\s*")

/** Parses the structured `【小节】` + `· ` format emitted by ModuleAiService. */
internal fun parseAiBody(body: String): List<AiBodySection> {
    val sections = mutableListOf<AiBodySection>()
    var currentHeading: String? = null
    val currentLines = mutableListOf<AiBodyLine>()

    fun flush() {
        if (currentHeading != null || currentLines.isNotEmpty()) {
            sections += AiBodySection(currentHeading, currentLines.toList())
            currentHeading = null
            currentLines.clear()
        }
    }

    body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val headerMatch = AI_SECTION_HEADER.matchEntire(line)
        if (headerMatch != null) {
            flush()
            currentHeading = headerMatch.groupValues[1].trim()
            val rest = headerMatch.groupValues[2].trim()
            if (rest.isNotEmpty()) {
                currentLines += AiBodyLine(rest, isBullet = false)
            }
        } else {
            val bulletMatch = AI_BULLET_PREFIX.find(line)
            if (bulletMatch != null) {
                val content = line.substring(bulletMatch.range.last + 1).trim()
                if (content.isNotEmpty()) currentLines += AiBodyLine(content, isBullet = true)
            } else {
                currentLines += AiBodyLine(line, isBullet = false)
            }
        }
    }
    flush()
    return sections
}

/** A plain explanation of the module and a verdict on whether this phone needs it. */
@Composable
internal fun ModuleAiSection(
    explain: AiSlotState,
    analyze: AiSlotState,
    onRunExplain: () -> Unit,
    onRunAnalyze: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeading(stringResource(R.string.ai_section), modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KomiButton(
                onClick = onRunExplain,
                label = stringResource(if (explain.text == null) R.string.ai_explain else R.string.ai_explain_again),
                variant = KomiButtonVariant.Outline,
                size = KomiButtonSize.Small,
                loading = explain.loading,
                enabled = !explain.loading,
            )
            KomiButton(
                onClick = onRunAnalyze,
                label = stringResource(if (analyze.text == null) R.string.ai_fit else R.string.ai_fit_again),
                variant = KomiButtonVariant.Tonal,
                size = KomiButtonSize.Small,
                loading = analyze.loading,
                enabled = !analyze.loading,
            )
        }
        AiResult(analyze, title = stringResource(R.string.ai_result_fit), verdict = true)
        AiResult(explain, title = stringResource(R.string.ai_result_explain), verdict = false)
    }
}

@Composable
private fun AiResult(slot: AiSlotState, title: String, verdict: Boolean) {
    val error = slot.error
    val text = slot.text
    if (error == null && text == null) return

    val colors = MaterialTheme.colorScheme
    val isDark = LocalIsDarkTheme.current
    var collapsed by rememberSaveable(title, text) { mutableStateOf(false) }

    val verdictLine = text?.lineSequence()?.firstOrNull { line ->
        line.startsWith("结论") || line.startsWith("Verdict", ignoreCase = true)
    }
    val verdictAccent = when {
        !verdict || verdictLine == null -> null
        "不建议" in verdictLine || "not recommended" in verdictLine.lowercase() -> colors.error
        "没必要" in verdictLine || "unnecessary" in verdictLine.lowercase() ->
            if (isDark) Color(0xFFF5B942) else Color(0xFFB4690E)
        "推荐" in verdictLine || "recommended" in verdictLine.lowercase() ->
            if (isDark) Color(0xFF4ADE80) else Color(0xFF15803D)
        else -> colors.primary
    }
    val cardBg = if (verdictAccent != null) {
        lerp(colors.surfaceContainerLow, verdictAccent, if (isDark) 0.14f else 0.08f)
    } else {
        colors.surfaceContainerLow
    }
    val borderColor = verdictAccent?.copy(alpha = if (isDark) 0.35f else 0.25f)
        ?: colors.outlineVariant.copy(alpha = 0.7f)
    val body = remember(text, verdict, verdictLine) {
        if (text == null) ""
        else if (verdict && verdictLine != null) text.replaceFirst(verdictLine, "").trim()
        else text
    }
    val sections = remember(body) { if (body.isBlank()) emptyList() else parseAiBody(body) }
    val bulletTint = verdictAccent ?: colors.primary

    KomiSurface(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).animateContentSize(),
        color = cardBg,
        borderColor = borderColor,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (verdict && verdictLine != null) {
                    val accent = verdictAccent ?: colors.primary
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = if (isDark) 0.22f else 0.14f),
                    ) {
                        KomiText(
                            text = verdictLine.replace("：", " · ").replace(":", " · "),
                            role = KomiTextRole.Label,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                } else {
                    KomiText(
                        text = title,
                        role = KomiTextRole.Label,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (sections.isNotEmpty()) {
                    IconButton(
                        onClick = { collapsed = !collapsed },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (collapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                            contentDescription = stringResource(if (collapsed) R.string.read_more else R.string.show_less),
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (error != null) {
                KomiText(
                    text = error,
                    role = KomiTextRole.Body,
                    color = colors.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            if (!collapsed && sections.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    sections.forEach { section ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            section.heading?.let { heading ->
                                KomiText(
                                    text = heading,
                                    role = KomiTextRole.Label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            section.lines.forEach { line ->
                                if (line.isBullet) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        KomiText(
                                            text = "\u2022",
                                            role = KomiTextRole.Body,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = bulletTint,
                                        )
                                        KomiText(
                                            text = line.text,
                                            role = KomiTextRole.Body,
                                            fontSize = 13.5.sp,
                                            color = colors.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                } else {
                                    KomiText(
                                        text = line.text,
                                        role = KomiTextRole.Body,
                                        fontSize = 13.5.sp,
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

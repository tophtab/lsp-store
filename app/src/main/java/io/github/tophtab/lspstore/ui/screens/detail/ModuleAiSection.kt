package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.ui.theme.LocalIsDarkTheme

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
                loading = explain.loading,
                enabled = !explain.loading,
            )
            KomiButton(
                onClick = onRunAnalyze,
                label = stringResource(if (analyze.text == null) R.string.ai_fit else R.string.ai_fit_again),
                variant = KomiButtonVariant.Tonal,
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

    KomiSurface(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).animateContentSize(),
        color = cardBg,
        borderColor = borderColor,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column {
            KomiText(text = title, role = KomiTextRole.Label, color = colors.onSurfaceVariant)
            if (error != null) {
                KomiText(
                    text = error,
                    role = KomiTextRole.Body,
                    color = colors.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (text != null) {
                if (verdict && verdictLine != null) {
                    val accent = verdictAccent ?: colors.primary
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = if (isDark) 0.22f else 0.14f),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        KomiText(
                            text = verdictLine.replace("：", " · ").replace(":", " · "),
                            role = KomiTextRole.Label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                val body = if (verdict && verdictLine != null) text.replaceFirst(verdictLine, "").trim() else text
                if (body.isNotBlank()) {
                    KomiText(
                        text = body,
                        role = KomiTextRole.Body,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

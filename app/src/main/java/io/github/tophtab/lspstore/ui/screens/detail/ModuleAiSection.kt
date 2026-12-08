package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

private class AiSlot {
    var text by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/** A plain explanation of the module and a verdict on whether this phone needs it. */
@Composable
internal fun ModuleAiSection(detail: ModuleDetail) {
    val container = LocalAppContainer.current
    val ai = container.moduleAi
    val scope = rememberCoroutineScope()
    val pkg = detail.module.packageName
    val explain = remember(pkg) { AiSlot().apply { text = ai.cached(ModuleAiService.Kind.EXPLAIN, detail) } }
    val analyze = remember(pkg) { AiSlot().apply { text = ai.cached(ModuleAiService.Kind.ANALYZE, detail) } }

    fun run(slot: AiSlot, force: Boolean, block: suspend () -> String) {
        if (slot.loading) return
        scope.launch {
            slot.loading = true
            slot.error = null
            try {
                slot.text = block()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                slot.error = e.message ?: e.javaClass.simpleName
            } finally {
                slot.loading = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Heading(stringResource(R.string.ai_section))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KomiButton(
                onClick = { run(explain, force = explain.text != null) { ai.explain(detail, force = explain.text != null) } },
                label = stringResource(if (explain.text == null) R.string.ai_explain else R.string.ai_explain_again),
                variant = KomiButtonVariant.Outline,
                loading = explain.loading,
                enabled = !explain.loading,
            )
            KomiButton(
                onClick = { run(analyze, force = analyze.text != null) { ai.analyze(detail, force = analyze.text != null) } },
                label = stringResource(if (analyze.text == null) R.string.ai_fit else R.string.ai_fit_again),
                loading = analyze.loading,
                enabled = !analyze.loading,
            )
        }
        if (!ai.configured) {
            KomiText(
                text = stringResource(R.string.ai_not_configured),
                role = KomiTextRole.Body,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        AiResult(analyze, title = stringResource(R.string.ai_result_fit), verdict = true)
        AiResult(explain, title = stringResource(R.string.ai_result_explain), verdict = false)
    }
}

@Composable
private fun AiResult(slot: AiSlot, title: String, verdict: Boolean) {
    val error = slot.error
    val text = slot.text
    if (error == null && text == null) return
    val verdictLine = text?.lineSequence()?.firstOrNull { it.startsWith("结论") }
    val color = when {
        !verdict || verdictLine == null -> MaterialTheme.colorScheme.surfaceVariant
        "不建议" in verdictLine -> Color(0x33E5484D)
        "没必要" in verdictLine -> Color(0x33E0A030)
        "推荐" in verdictLine -> Color(0x3330A46C)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    KomiSurface(modifier = Modifier.fillMaxWidth().padding(top = 10.dp).animateContentSize(), color = color) {
        Column(modifier = Modifier.padding(14.dp)) {
            KomiText(text = title, role = KomiTextRole.Label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (error != null) {
                KomiText(text = error, role = KomiTextRole.Body, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            }
            if (text != null) {
                if (verdict && verdictLine != null) {
                    KomiText(
                        text = verdictLine.replace("：", "  "),
                        role = KomiTextRole.Title,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                val body = if (verdict && verdictLine != null) text.replaceFirst(verdictLine, "").trim() else text
                KomiText(text = body, role = KomiTextRole.Body, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    KomiText(
        text = text,
        role = KomiTextRole.Title,
        fontSize = 18.sp,
        modifier = Modifier.padding(bottom = 10.dp),
    )
}

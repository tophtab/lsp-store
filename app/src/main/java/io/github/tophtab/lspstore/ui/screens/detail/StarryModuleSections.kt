package io.github.tophtab.lspstore.ui.screens.detail

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.community.CommunityComment
import io.github.tophtab.lspstore.data.community.CommunityIssue
import io.github.tophtab.lspstore.data.community.CommunityThreads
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

/** "AI 看看": a plain explanation and a does-my-phone-need-this verdict, via DeepSeek. */
@Composable
internal fun StarryAiSection(detail: ModuleDetail) {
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
        StarryHeading("AI 看看")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KomiButton(
                onClick = { run(explain, force = explain.text != null) { ai.explain(detail, force = explain.text != null) } },
                label = if (explain.text == null) "通俗解释" else "重新解释",
                variant = KomiButtonVariant.Outline,
                loading = explain.loading,
                enabled = !explain.loading,
            )
            KomiButton(
                onClick = { run(analyze, force = analyze.text != null) { ai.analyze(detail, force = analyze.text != null) } },
                label = if (analyze.text == null) "适合我的手机吗？" else "重新分析",
                loading = analyze.loading,
                enabled = !analyze.loading,
            )
        }
        if (!ai.configured) {
            KomiText(
                text = "需要先配置 DeepSeek：设置 → 群星工具 → AI 设置，或在群星面板「密钥」里推送。",
                role = KomiTextRole.Body,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        AiResult(analyze, title = "适合我的手机吗", verdict = true)
        AiResult(explain, title = "它到底是干什么的", verdict = false)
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

/** GitHub issues of the module's repos, plus an AI digest of what people report. */
@Composable
internal fun StarryCommunitySection(detail: ModuleDetail) {
    val container = LocalAppContainer.current
    val community = container.community
    val ai = container.moduleAi
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkg = detail.module.packageName
    var threads by remember(pkg) { mutableStateOf<CommunityThreads?>(null) }
    var loading by remember(pkg) { mutableStateOf(false) }
    var error by remember(pkg) { mutableStateOf<String?>(null) }
    var showAll by remember(pkg) { mutableStateOf(false) }
    val digest = remember(pkg) { AiSlot().apply { text = ai.cached(ModuleAiService.Kind.COMMUNITY, detail) } }

    fun load() {
        scope.launch {
            loading = true
            error = null
            try {
                threads = community.threads(detail)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(pkg) { if (threads == null) load() }

    Column(modifier = Modifier.fillMaxWidth()) {
        StarryHeading("社区讨论 · GitHub")
        val t = threads
        when {
            loading && t == null -> KomiText(text = "正在读取 GitHub 上的讨论…", role = KomiTextRole.Body, fontSize = 13.sp)
            error != null && t == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                KomiText(text = error.orEmpty(), role = KomiTextRole.Body, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                KomiButton(onClick = ::load, label = "重试", variant = KomiButtonVariant.Text)
            }
            t != null && t.issues.isEmpty() -> KomiText(
                text = "还没有人在 ${t.repos.joinToString { it.slug }} 发过讨论。",
                role = KomiTextRole.Body,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            t != null -> {
                val open = t.issues.count { it.open }
                KomiText(
                    text = "${t.issues.size} 个讨论（$open 个未解决），来自 ${t.repos.joinToString { it.slug }}",
                    role = KomiTextRole.Body,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    KomiButton(
                        onClick = {
                            if (!digest.loading) scope.launch {
                                digest.loading = true
                                digest.error = null
                                try {
                                    digest.text = ai.summarizeCommunity(detail, t.issues, force = digest.text != null)
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (e: Exception) {
                                    digest.error = e.message
                                } finally {
                                    digest.loading = false
                                }
                            }
                        },
                        label = if (digest.text == null) "AI 总结大家的反馈" else "重新总结",
                        variant = KomiButtonVariant.Outline,
                        loading = digest.loading,
                        enabled = !digest.loading,
                    )
                    KomiButton(
                        onClick = {
                            val url = t.repos.first().url + "/issues"
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        },
                        label = "去 GitHub 发言",
                        variant = KomiButtonVariant.Text,
                    )
                }
                AiResult(digest, title = "大家怎么说", verdict = false)
                val shown = if (showAll) t.issues else t.issues.take(6)
                shown.forEach { issue -> IssueCard(issue) }
                if (t.issues.size > 6) {
                    KomiButton(
                        onClick = { showAll = !showAll },
                        label = if (showAll) "收起" else "查看全部 ${t.issues.size} 个讨论",
                        variant = KomiButtonVariant.Text,
                    )
                }
            }
        }
    }
}

@Composable
private fun IssueCard(issue: CommunityIssue) {
    val community = LocalAppContainer.current.community
    val scope = rememberCoroutineScope()
    var expanded by remember(issue.url) { mutableStateOf(false) }
    val comments = remember(issue.url) { mutableStateMapOf<String, List<CommunityComment>>() }
    var loading by remember(issue.url) { mutableStateOf(false) }
    var error by remember(issue.url) { mutableStateOf<String?>(null) }

    KomiSurface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).animateContentSize(),
        onClick = {
            expanded = !expanded
            if (expanded && comments.isEmpty() && issue.comments > 0 && !loading) {
                scope.launch {
                    loading = true
                    error = null
                    try {
                        comments["c"] = community.comments(issue)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        error = e.message
                    } finally {
                        loading = false
                    }
                }
            }
        },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KomiText(
                    text = if (issue.open) "● 未解决" else "✓ 已关闭",
                    role = KomiTextRole.Label,
                    fontSize = 11.sp,
                    color = if (issue.open) Color(0xFF30A46C) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KomiText(
                    text = "  #${issue.number} · ${issue.author} · ${issue.updatedAt.take(10)} · 💬 ${issue.comments}",
                    role = KomiTextRole.Label,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            KomiText(
                text = issue.title,
                role = KomiTextRole.Body,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (issue.body.isNotBlank()) {
                KomiText(
                    text = issue.body,
                    role = KomiTextRole.Body,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 40 else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (expanded) {
                when {
                    loading -> KomiText(text = "加载回复…", role = KomiTextRole.Body, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                    error != null -> KomiText(text = error.orEmpty(), role = KomiTextRole.Body, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                }
                comments["c"].orEmpty().forEach { c ->
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        KomiText(
                            text = "${c.author} · ${c.createdAt.take(10)}",
                            role = KomiTextRole.Label,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        KomiText(text = c.body, role = KomiTextRole.Body, fontSize = 13.sp, maxLines = 30, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun StarryHeading(text: String) {
    KomiText(
        text = text,
        role = KomiTextRole.Title,
        fontSize = 18.sp,
        modifier = Modifier.padding(bottom = 10.dp),
    )
}

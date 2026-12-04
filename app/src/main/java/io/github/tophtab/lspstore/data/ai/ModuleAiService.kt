package io.github.tophtab.lspstore.data.ai

import android.content.Context
import android.os.Build
import android.text.Html
import io.github.tophtab.lspstore.data.community.CommunityIssue
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The three AI features on the module page, all answered in plain Chinese:
 *  - [explain]: what the module actually does, for when the summary is vague
 *  - [analyze]: whether it is worth installing on *this* phone
 *  - [summarizeCommunity]: what people report in the GitHub issues
 *
 * Answers are cached on disk by a hash of the exact prompt, so reopening a page
 * costs nothing until the module, the device or the installed modules change.
 */
class ModuleAiService(
    context: Context,
    private val ai: AiClient,
    private val installed: InstalledModulesRepository,
    private val deviceProfile: () -> DeviceProfile,
) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.filesDir, "starry_ai").apply { mkdirs() }

    val configured: Boolean get() = ai.configured

    fun cached(kind: Kind, detail: ModuleDetail): String? =
        File(cacheDir, cacheName(kind, detail.module.packageName)).takeIf { it.isFile }?.readText()?.substringAfter('\n')

    suspend fun explain(detail: ModuleDetail, force: Boolean = false): String {
        val prompt = buildString {
            appendModuleBasics(detail)
            appendLine("【README（节选）】")
            appendLine(readmeText(detail, 6000))
        }
        return ask(Kind.EXPLAIN, detail, EXPLAIN_SYSTEM, prompt, force, maxTokens = 1100)
    }

    suspend fun analyze(detail: ModuleDetail, force: Boolean = false): String {
        val device = deviceContext()
        val modules = withContext(Dispatchers.IO) {
            (installed.getCachedInstalledModules() ?: runCatching { installed.getInstalledModules() }.getOrNull())
                .orEmpty()
                .filter { it.isXposedModule && it.packageName != appContext.packageName }
        }
        val self = modules.firstOrNull { it.packageName == detail.module.packageName }
        val scopeStatus = detail.scope.take(30).map { pkg -> pkg to (pkg == "android" || pkg == "system" || isInstalled(pkg)) }
        val prompt = buildString {
            appendLine("【我的设备】")
            appendLine(device)
            appendLine()
            appendModuleBasics(detail)
            appendLine("【这个模块我装了吗】" + (self?.let { "已安装 ${it.versionName ?: it.versionCode}" } ?: "没装"))
            if (scopeStatus.isNotEmpty()) {
                appendLine("【它推荐的作用域在我手机上】")
                scopeStatus.forEach { (pkg, ok) -> appendLine("- $pkg：" + if (ok) "有" else "没装这个应用") }
            }
            appendLine("【我已经装的其他 Xposed 模块】")
            if (modules.isEmpty()) appendLine("（读取不到）")
            modules.filter { it.packageName != detail.module.packageName }.take(60).forEach {
                appendLine("- ${it.label}（${it.packageName}）" + (it.description?.take(60)?.let { d -> "：$d" } ?: ""))
            }
            appendLine("【README（节选）】")
            appendLine(readmeText(detail, 3500))
        }
        return ask(Kind.ANALYZE, detail, ANALYZE_SYSTEM, prompt, force, maxTokens = 1100)
    }

    suspend fun summarizeCommunity(detail: ModuleDetail, issues: List<CommunityIssue>, force: Boolean = false): String {
        val prompt = buildString {
            appendModuleBasics(detail)
            appendLine("【我的设备】")
            appendLine(deviceContext())
            appendLine()
            appendLine("【GitHub 上的讨论（按最近活跃排序）】")
            issues.take(25).forEach { i ->
                appendLine("#${i.number} [${if (i.open) "未解决" else "已关闭"}] ${i.title}（${i.comments} 条回复，${i.updatedAt.take(10)}）")
                i.body.replace(Regex("\\s+"), " ").take(300).takeIf { it.isNotBlank() }?.let { appendLine("  $it") }
            }
        }
        return ask(Kind.COMMUNITY, detail, COMMUNITY_SYSTEM, prompt, force, maxTokens = 900)
    }

    enum class Kind { EXPLAIN, ANALYZE, COMMUNITY }

    private suspend fun ask(
        kind: Kind,
        detail: ModuleDetail,
        system: String,
        prompt: String,
        force: Boolean,
        maxTokens: Int,
    ): String {
        val file = File(cacheDir, cacheName(kind, detail.module.packageName))
        val hash = sha1(system + "\n" + prompt)
        if (!force && file.isFile) {
            val text = withContext(Dispatchers.IO) { file.readText() }
            if (text.substringBefore('\n') == hash) return text.substringAfter('\n')
        }
        val answer = ai.chat(system, prompt, maxTokens)
        withContext(Dispatchers.IO) { runCatching { file.writeText(hash + "\n" + answer) } }
        return answer
    }

    private fun cacheName(kind: Kind, pkg: String) = "${kind.name.lowercase()}_$pkg.txt"

    private fun StringBuilder.appendModuleBasics(detail: ModuleDetail) {
        val m = detail.module
        appendLine("【模块】${m.title}（包名 ${m.packageName}）")
        m.summary?.let { appendLine("【简介】$it") }
        appendLine("【星标】${m.stars}")
        detail.releases.firstOrNull()?.let { appendLine("【最新版本】${it.name?.takeIf { n -> n.isNotBlank() } ?: it.tagName}，发布于 ${it.publishedAt.toString().take(10)}") }
        if (detail.scope.isNotEmpty()) appendLine("【推荐作用域】" + detail.scope.joinToString())
        detail.sourceUrl?.let { appendLine("【源码】$it") }
        appendLine()
    }

    private fun readmeText(detail: ModuleDetail, limit: Int): String {
        val html = detail.readmeHtml ?: return "（没有 README）"
        return Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString()
            .replace(Regex("\n{3,}"), "\n\n").trim().take(limit)
    }

    private fun isInstalled(pkg: String): Boolean =
        runCatching { appContext.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private suspend fun deviceContext(): String = withContext(Dispatchers.IO) {
        val p = deviceProfile()
        val rom = listOf(
            "ro.build.version.oplusrom.display",
            "ro.build.version.oplusrom",
            "ro.build.version.realmeui",
            "ro.mi.os.version.name",
            "ro.miui.ui.version.name",
            "ro.build.version.oneui",
        ).firstNotNullOfOrNull { prop(it)?.let { v -> "$it=$v" } }
        buildString {
            appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）")
            appendLine("系统：Android ${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}），${Build.DISPLAY}")
            rom?.let { appendLine("厂商系统：$it") }
            p.vendorOs?.let { appendLine("系统家族：${it.family} ${it.major ?: ""}") }
            appendLine("LSPosed API：${p.lsposedApi ?: "未知"}")
            appendLine("CPU 架构：${p.abis.joinToString()}")
            append("Root：KernelSU（临时 root，只能软重启）")
        }
    }

    private fun prop(name: String): String? = runCatching {
        val proc = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().readText().trim().also { proc.waitFor() }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val EXPLAIN_SYSTEM = """你是 Android Xposed/LSPosed 模块专家，负责把模块讲给普通用户听。只用简体中文，说人话，不要营销腔，不确定的就说不确定，不要编造 README 里没有的功能。
按下面的格式输出纯文本（不要用 Markdown 表格、不要用 # 标题）：
【一句话】它是干什么的
【具体能做什么】3~6 条，每条以“· ”开头
【作用于】它要勾选哪些应用的作用域，改的是哪个应用
【怎么用】激活、勾选作用域、需要重启哪个应用或软重启
【注意】风险、副作用、依赖（例如需要特定系统/root/其他模块）"""

        const val ANALYZE_SYSTEM = """你是 Android Xposed/LSPosed 模块专家，判断某个模块对这台具体的手机有没有必要装。只用简体中文，直说结论，理由要基于我给的设备信息、已装模块和模块说明，不要编造。
第一行必须严格是以下之一：
结论：推荐
结论：可选
结论：没必要
结论：不建议
然后输出：
【为什么】2~5 条，每条以“· ”开头（例如：针对的系统/应用我有没有、是否适配我的 ROM、和我已装模块是否重复或冲突）
【冲突/重复】点名已装的哪些模块功能重叠或可能冲突；没有就写“无”
【如果要装】需要注意什么（作用域、软重启、可能的风险）"""

        const val COMMUNITY_SYSTEM = """你是 Android Xposed/LSPosed 模块专家，帮用户快速看懂 GitHub 上大家对这个模块的反馈。只用简体中文，基于我给的讨论内容总结，不要编造。
输出纯文本：
【整体口碑】一两句话
【常见问题】最多 5 条，每条以“· ”开头，注明是否已解决
【和我的设备相关的】有没有提到和我的系统/机型类似的情况；没有就写“没看到”
【作者维护情况】回复是否及时、问题是否在修"""
    }
}

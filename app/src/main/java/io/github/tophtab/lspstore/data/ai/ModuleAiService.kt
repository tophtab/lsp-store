package io.github.tophtab.lspstore.data.ai

import android.content.Context
import android.os.Build
import android.text.Html
import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
import io.github.tophtab.lspstore.data.device.getPackageInfoCompat
import io.github.tophtab.lspstore.data.device.readSystemProperty
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.model.runProcess
import io.github.tophtab.lspstore.domain.model.sha256Hex
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The two AI features on the module page, answered in the active system locale:
 *  - [explain]: what the module actually does, for when the summary is vague
 *  - [analyze]: whether it is worth installing on *this* phone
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
    private val cacheDir by lazy {
        File(appContext.filesDir, "starry_ai").takeIf { it.exists() }?.deleteRecursively()
        File(appContext.cacheDir, "starry_ai").apply { mkdirs() }
    }
    private var cachedRom: String? = null
    private var romChecked = false

    suspend fun cached(
        kind: Kind,
        detail: ModuleDetail,
    ): String? =
        withContext(Dispatchers.IO) {
            if (!cacheFileFor(cacheDir, kind, detail.module.packageName).isFile) return@withContext null
            val expectedHash = preparePromptOnIo(kind, detail).hash
            readCachedAnswerOnIo({ cacheDir }, kind, detail.module.packageName, expectedHash = expectedHash)
        }

    suspend fun explain(
        detail: ModuleDetail,
        force: Boolean = false,
    ): String = ask(Kind.EXPLAIN, detail, force, maxTokens = 1100)

    suspend fun analyze(
        detail: ModuleDetail,
        force: Boolean = false,
    ): String = ask(Kind.ANALYZE, detail, force, maxTokens = 1100)

    enum class Kind { EXPLAIN, ANALYZE }

    private data class PreparedPrompt(
        val system: String,
        val prompt: String,
        val hash: String,
    )

    private suspend fun preparePromptOnIo(
        kind: Kind,
        detail: ModuleDetail,
    ): PreparedPrompt {
        val model = ai.currentModel()
        val locale = Locale.getDefault()
        val localeTag = locale.toLanguageTag()
        val (system, prompt) =
            when (kind) {
                Kind.EXPLAIN -> {
                    explainSystemPrompt(locale) to buildExplainPrompt(detail, readmeText(detail, 6000))
                }

                Kind.ANALYZE -> {
                    val device = deviceContext()
                    val modules =
                        (installed.getCachedInstalledModules() ?: runCatchingCancellable { installed.getInstalledModules() }.getOrNull())
                            .orEmpty()
                            .filter { it.isXposedModule && it.packageName != appContext.packageName }
                    val scopeStatus =
                        detail.scope.take(30).map { pkg ->
                            pkg to (pkg == "android" || pkg == "system" || isInstalled(pkg))
                        }
                    analyzeSystemPrompt(locale) to buildAnalyzePrompt(detail, device, modules, scopeStatus, readmeText(detail, 3500))
                }
            }
        return PreparedPrompt(
            system = system,
            prompt = prompt,
            hash = promptFingerprint(model, localeTag, system, prompt),
        )
    }

    private suspend fun ask(
        kind: Kind,
        detail: ModuleDetail,
        force: Boolean,
        maxTokens: Int,
    ): String {
        val (prepared, file, cached) =
            withContext(Dispatchers.IO) {
                val prompt = preparePromptOnIo(kind, detail)
                val cacheFile = cacheFileFor(cacheDir, kind, detail.module.packageName)
                val hit = if (!force) readCacheFile(cacheFile, expectedHash = prompt.hash) else null
                Triple(prompt, cacheFile, hit)
            }
        if (cached != null) return cached
        val answer = ai.chat(prepared.system, prepared.prompt, maxTokens)
        withContext(Dispatchers.IO) {
            runCatchingCancellable { writeCacheAtomically(file, prepared.hash + "\n" + answer) }
        }
        return answer
    }

    private fun readmeText(
        detail: ModuleDetail,
        limit: Int,
    ): String {
        val html = detail.readmeHtml ?: return "（没有 README）"
        return Html
            .fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
            .toString()
            .replace(CONSECUTIVE_NEWLINES, "\n\n")
            .trim()
            .take(limit)
    }

    private fun isInstalled(pkg: String): Boolean =
        runCatching {
            appContext.packageManager.getPackageInfoCompat(pkg)
            true
        }.getOrDefault(false)

    private suspend fun deviceContext(): String =
        withContext(Dispatchers.IO) {
            val p = deviceProfile()
            val rom = readCachedRomProperty()
            buildString {
                appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）")
                appendLine("系统：Android ${Build.VERSION.RELEASE}（SDK ${Build.VERSION.SDK_INT}），${Build.DISPLAY}")
                rom?.let { appendLine("厂商系统：$it") }
                p.vendorOs?.let { appendLine("系统家族：${it.family} ${it.major ?: ""}") }
                appendLine("LSPosed API：${p.lsposedApi ?: "未知"}")
                append("CPU 架构：${p.abis.joinToString()}")
            }
        }

    private suspend fun readCachedRomProperty(): String? {
        if (romChecked) return cachedRom
        val canReflect =
            io.github.tophtab.lspstore.data.device
                .canReflectSystemProperties()
        val resolved =
            ROM_PROP_KEYS.firstNotNullOfOrNull { key ->
                val value =
                    readSystemProperty(key).takeIf { it.isNotBlank() }
                        ?: if (canReflect) {
                            null
                        } else {
                            runProcess(listOf("getprop", key), timeoutMs = 2_000L)?.output?.trim()?.takeIf { it.isNotBlank() }
                        }
                value?.let { "$key=$it" }
            }
        cachedRom = resolved
        romChecked = true
        return resolved
    }

    internal companion object {
        private val CONSECUTIVE_NEWLINES = Regex("\n{3,}")
        private val ROM_PROP_KEYS =
            listOf(
                "ro.build.version.oplusrom.display",
                "ro.build.version.oplusrom",
                "ro.build.version.realmeui",
                "ro.mi.os.version.name",
                "ro.miui.ui.version.name",
                "ro.build.version.oneui",
            )

        internal fun promptFingerprint(
            model: String,
            localeTag: String,
            system: String,
            prompt: String,
        ): String = sha256Hex("$model\n$localeTag\n$system\n$prompt")

        internal fun buildExplainPrompt(
            detail: ModuleDetail,
            readmeText: String,
        ): String =
            buildString {
                appendModuleBasics(detail)
                appendLine("【README（节选）】")
                appendLine(readmeText)
            }

        internal fun buildAnalyzePrompt(
            detail: ModuleDetail,
            device: String,
            modules: List<InstalledModule>,
            scopeStatus: List<Pair<String, Boolean>>,
            readmeText: String,
        ): String {
            val self = modules.firstOrNull { it.packageName == detail.module.packageName }
            return buildString {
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
                appendLine(readmeText)
            }
        }

        private fun StringBuilder.appendModuleBasics(detail: ModuleDetail) {
            val m = detail.module
            appendLine("【模块】${m.title}（包名 ${m.packageName}）")
            m.summary?.let { appendLine("【简介】$it") }
            appendLine("【星标】${m.stars}")
            detail.releases.firstOrNull()?.let {
                appendLine(
                    "【最新版本】${it.name?.takeIf { n ->
                        n.isNotBlank()
                    } ?: it.tagName}，发布于 ${it.publishedAt.toString().take(10)}",
                )
            }
            if (detail.scope.isNotEmpty()) appendLine("【推荐作用域】" + detail.scope.joinToString())
            detail.sourceUrl?.let { appendLine("【源码】$it") }
            appendLine()
        }

        /** Hash-derived filename so an untrusted package name can never escape [dir]. */
        internal fun cacheFileFor(
            dir: File,
            kind: Kind,
            packageName: String,
        ): File = File(dir, "${kind.name.lowercase()}_${sha256Hex(packageName, byteCount = 16)}.txt")

        internal suspend fun readCachedAnswerOnIo(
            resolveDir: () -> File,
            kind: Kind,
            packageName: String,
            expectedHash: String,
        ): String? =
            withContext(Dispatchers.IO) {
                readCacheFile(cacheFileFor(resolveDir(), kind, packageName), expectedHash)
            }

        private fun readCacheFile(
            file: File,
            expectedHash: String,
        ): String? =
            runCatchingCancellable {
                if (!file.isFile) return@runCatchingCancellable null
                val text = file.readText()
                if (text.substringBefore('\n') != expectedHash) {
                    file.delete()
                    return@runCatchingCancellable null
                }
                text.substringAfter('\n', "").takeIf { it.isNotBlank() }
            }.getOrNull()

        internal fun explainSystemPrompt(locale: Locale = Locale.getDefault()): String {
            if (locale.language.equals("zh", ignoreCase = true)) {
                return EXPLAIN_SYSTEM_ZH
            }
            val targetLanguage = describeTargetLanguage(locale)
            return """You are an Android Xposed/LSPosed module expert explaining modules to everyday users. Reply strictly in $targetLanguage using plain, direct language with no marketing hype. If something is uncertain, say so, and never invent features not supported by the README.
Output plain text with localized section headings wrapped in [...] (no Markdown tables, no # headings):
[Summary] One-sentence summary of what it does
[What it can do] 3-6 items, each starting with "· "
[Target apps] Which app scopes to enable and which app it modifies
[How to use] Activation, scope selection, and which app to restart or soft reboot
[Notes] Risks, side effects, and requirements (e.g. specific ROM, root, or other modules)"""
        }

        internal fun analyzeSystemPrompt(locale: Locale = Locale.getDefault()): String {
            if (locale.language.equals("zh", ignoreCase = true)) {
                return ANALYZE_SYSTEM_ZH
            }
            val targetLanguage = describeTargetLanguage(locale)
            return """You are an Android Xposed/LSPosed module expert deciding whether a module is worth installing on this specific phone. Reply strictly in $targetLanguage with a direct verdict grounded only in the provided device info, installed modules, and module details; do not fabricate.
The first line must be strictly one of:
Verdict: Recommended
Verdict: Optional
Verdict: Unnecessary
Verdict: Not recommended
Then output plain text with localized section headings wrapped in [...] (no Markdown tables, no # headings):
[Why] 2-5 items, each starting with "· " (e.g. whether the target app/ROM is present, compatibility, overlap or conflict with installed modules)
[Conflicts / Overlap] Name installed modules that overlap or may conflict; write "None" in $targetLanguage if none
[If installing] What to watch out for (scope, soft reboot, potential risks)"""
        }

        private fun describeTargetLanguage(locale: Locale): String {
            val languageName = locale.getDisplayLanguage(Locale.ENGLISH).trim()
            val languageTag = locale.toLanguageTag().ifBlank { "en" }
            return if (languageName.isNotEmpty() && !languageName.equals(languageTag, ignoreCase = true)) {
                "$languageName ($languageTag)"
            } else {
                languageTag
            }
        }

        private const val EXPLAIN_SYSTEM_ZH = """你是 Android Xposed/LSPosed 模块专家，负责把模块讲给普通用户听。只用简体中文，说人话，不要营销腔，不确定的就说不确定，不要编造 README 里没有的功能。
按下面的格式输出纯文本（不要用 Markdown 表格、不要用 # 标题）：
【一句话】它是干什么的
【具体能做什么】3~6 条，每条以“· ”开头
【作用于】它要勾选哪些应用的作用域，改的是哪个应用
【怎么用】激活、勾选作用域、需要重启哪个应用或软重启
【注意】风险、副作用、依赖（例如需要特定系统/root/其他模块）"""

        private const val ANALYZE_SYSTEM_ZH = """你是 Android Xposed/LSPosed 模块专家，判断某个模块对这台具体的手机有没有必要装。只用简体中文，直说结论，理由要基于我给的设备信息、已装模块和模块说明，不要编造。
第一行必须严格是以下之一：
结论：推荐
结论：可选
结论：没必要
结论：不建议
然后输出：
【为什么】2~5 条，每条以“· ”开头（例如：针对的系统/应用我有没有、是否适配我的 ROM、和我已装模块是否重复或冲突）
【冲突/重复】点名已装的哪些模块功能重叠或可能冲突；没有就写“无”
【如果要装】需要注意什么（作用域、软重启、可能的风险）"""
    }
}

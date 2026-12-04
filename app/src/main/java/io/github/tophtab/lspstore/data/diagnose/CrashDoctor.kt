package io.github.tophtab.lspstore.data.diagnose

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One crashed process, from a tombstone or a Java FATAL EXCEPTION. */
data class CrashEvent(
    val time: Instant,
    val process: String,
    /** "SIGILL", "SIGSEGV", "java.lang.NullPointerException", ... */
    val kind: String,
    val abort: String?,
    /** Top frames, most specific first. */
    val frames: List<String>,
) {
    /** The app package that owns the process (strips ":service" suffixes). */
    val packageName: String
        get() = when (process) {
            "system_server" -> "system"
            else -> process.substringBefore(':')
        }

    /** Same signal + same top frame = the same bug hitting several processes. */
    val signature: String
        get() = kind + " @ " + (frames.firstOrNull()?.let(::normalizeFrame) ?: "?")
}

data class ModuleSuspect(
    val packageName: String,
    val enabled: Boolean,
    val label: String,
    val score: Int,
    val reasons: List<String>,
    val coveredProcesses: Set<String>,
    val hasNativeHook: Boolean,
    val lastUpdate: Instant?,
)

data class CrashReport(
    val generatedAt: Instant,
    val events: List<CrashEvent>,
    /** The latest burst of crashes the analysis is about. */
    val storm: List<CrashEvent>,
    val crashedPackages: Set<String>,
    val signatures: Map<String, Int>,
    val afterSoftReboot: Boolean,
    val softReboots: List<Instant>,
    val safeMode: Boolean,
    val safeModeNotes: List<String>,
    val suspects: List<ModuleSuspect>,
    val pairSuspects: List<Pair<String, String>>,
    val verdict: String,
    val enabledModules: Int,
) {
    fun toText(): String = buildString {
        appendLine(verdict)
        appendLine()
        appendLine(t("崩溃进程", "Crashed processes") + ": " + crashedPackages.joinToString())
        signatures.forEach { (sig, n) -> appendLine("  $n × $sig") }
        if (afterSoftReboot) appendLine(t("崩溃发生在软重启之后", "Crashes started right after a soft reboot"))
        if (safeMode) appendLine(t("LSPosed 已进入安全模式", "LSPosed is in safe mode"))
        appendLine()
        suspects.take(5).forEachIndexed { i, s ->
            val off = if (s.enabled) "" else t(" [已停用]", " [disabled]")
            appendLine("${i + 1}. ${s.label} (${s.packageName})  ${s.score}$off")
            s.reasons.forEach { appendLine("   - $it") }
        }
        if (pairSuspects.isNotEmpty()) {
            appendLine()
            appendLine(t("组合嫌疑", "Combination suspects") + ":")
            pairSuspects.forEach { (a, b) -> appendLine("  $a + $b") }
        }
        storm.firstOrNull()?.let { e ->
            appendLine()
            appendLine("${e.process}  ${e.kind}")
            e.abort?.let { appendLine("  abort: $it") }
            e.frames.take(8).forEach { appendLine("  $it") }
        }
    }
}

class DoctorException(message: String) : Exception(message)

/**
 * Finds the LSPosed module most likely behind a crash loop.
 *
 * It does by hand what one would do with adb: read the crash buffer and the
 * newest tombstones, read LSPosed's own config database for every enabled
 * module's scope, then rank modules by how well their scope explains the set of
 * processes that crashed, plus native hooks, mentions in the stack and how
 * recently each module changed.
 */
class CrashDoctor(private val context: Context) {

    private companion object {
        val DB_FILES = listOf("modules_config.db", "modules_config.db-wal", "modules_config.db-shm")
    }

    suspend fun diagnose(): CrashReport = withContext(Dispatchers.IO) {
        val work = File(context.cacheDir, "doctor").apply { deleteRecursively(); mkdirs() }
        // Created by the app so they carry the app's SELinux label; root only
        // rewrites their contents, which a root-created file would not allow us to read.
        DB_FILES.forEach { File(work, it).createNewFile() }
        val output = RootShell.run(collectScript(work.absolutePath), context.cacheDir)
            ?: throw DoctorException(t("没有拿到 root 权限（需要在 root 管理器里授权 LSP Store）", "Root access was denied"))
        val sections = splitSections(output)
        val events = parseCrashBuffer(sections["CRASH"].orEmpty()) +
            parseTombstones(sections["TOMB"].orEmpty())
        val lspLines = sections["LSPLOG"].orEmpty()
        val softReboots = parseSoftReboots(sections["SOFT"].orEmpty())
        val safeNotes = (sections["NOTIF"].orEmpty() + lspLines.filter { "SafeMode" in it })
            .map { it.trim() }.distinct().takeLast(6)
        val safeMode = sections["NOTIF"].orEmpty().any {
            "String (" in it && ("安全模式" in it || "safe mode" in it.lowercase())
        }
        val modules = readModules(work)
        work.deleteRecursively()
        analyze(dedupe(events), lspLines, softReboots, safeMode, safeNotes, modules)
    }

    // ---- collection -------------------------------------------------------

    private fun collectScript(dest: String): String = """
        echo '@@CRASH'
        logcat -b crash -d -v epoch -t 6000 2>/dev/null
        echo '@@TOMB'
        for t in $(ls -t /data/tombstones/ 2>/dev/null | grep -v '\.pb$' | head -n 12); do
          echo "##T ${'$'}t"
          head -c 200000 "/data/tombstones/${'$'}t" | grep -E '^Timestamp:|>>> | <<<|^signal |^Abort message|^ +#[0-9]+ pc|^Cmdline:' | head -n 40
        done
        echo '@@LSPLOG'
        for f in /data/adb/lspd/log/verbose_*.log /data/adb/lspd/log.old/verbose_*.log; do
          [ -f "${'$'}f" ] && grep -hE 'SafeMode|E/LSPosedFramework|crashed' "${'$'}f" 2>/dev/null | tail -n 600
        done
        echo '@@SOFT'
        for f in /data/adb/lspd/log/*.log /data/adb/lspd/log.old/*.log; do
          [ -f "${'$'}f" ] && grep -hE 'command: SoftReboot|emulating soft_reboot' "${'$'}f" 2>/dev/null
        done
        echo '@@NOTIF'
        dumpsys notification --noredact 2>/dev/null | grep -E 'android\.(title|text)=String \(' | grep -iE 'LSPosed|安全模式|safe mode' | head -n 6
        echo '@@DB'
        for n in modules_config.db modules_config.db-wal modules_config.db-shm; do
          if [ -f "/data/adb/lspd/config/${'$'}n" ]; then cat "/data/adb/lspd/config/${'$'}n" > "$dest/${'$'}n"; else : > "$dest/${'$'}n"; fi
        done
        ls -l "$dest"
        echo '@@END'
    """.trimIndent()

    private fun splitSections(output: String): Map<String, List<String>> {
        val map = mutableMapOf<String, MutableList<String>>()
        var current: MutableList<String>? = null
        output.lineSequence().forEach { line ->
            if (line.startsWith("@@")) {
                current = mutableListOf<String>().also { map[line.removePrefix("@@").trim()] = it }
            } else {
                current?.add(line)
            }
        }
        return map
    }

    // ---- crash parsing ----------------------------------------------------

    private val logLine = Regex("""^\s*(\d+)\.(\d+)\s+(?:\S+\s+)?(\d+)\s+(\d+)\s+([VDIWEFA])\s+([^:]*?)\s*:\s?(.*)$""")
    private val procLine = Regex(""">>>\s+(\S+)\s+<<<""")
    private val signalLine = Regex("""signal\s+\d+\s+\((\w+)\)""")
    private val frameLine = Regex("""^\s*#\d+\s+pc\s+[0-9a-fA-F]+\s+(.*)$""")

    private class Building(val time: Instant) {
        var process: String? = null
        var kind: String? = null
        var abort: String? = null
        val frames = mutableListOf<String>()
    }

    private fun parseCrashBuffer(lines: List<String>): List<CrashEvent> {
        val native = linkedMapOf<Int, Building>()
        val java = linkedMapOf<Int, Building>()
        for (raw in lines) {
            val m = logLine.find(raw) ?: continue
            val time = Instant.ofEpochSecond(m.groupValues[1].toLong(), m.groupValues[2].padEnd(3, '0').take(3).toLong() * 1_000_000)
            val pid = m.groupValues[3].toInt()
            val tag = m.groupValues[6].trim()
            val msg = m.groupValues[7]
            when (tag) {
                "DEBUG" -> {
                    procLine.find(msg)?.let {
                        native[pid] = Building(time).apply { process = it.groupValues[1] }
                    }
                    val b = native[pid] ?: continue
                    signalLine.find(msg)?.let { if (b.kind == null) b.kind = it.groupValues[1] }
                    if (msg.trimStart().startsWith("Abort message")) b.abort = msg.substringAfter(":").trim().trim('\'')
                    frameLine.find(msg)?.let { if (b.frames.size < 40) b.frames += it.groupValues[1].trim() }
                }
                "AndroidRuntime" -> {
                    val text = msg.trim()
                    if (text.startsWith("FATAL EXCEPTION") || text.startsWith("*** FATAL EXCEPTION IN SYSTEM PROCESS")) {
                        java[pid] = Building(time).apply {
                            if ("SYSTEM PROCESS" in text) process = "system_server"
                        }
                        continue
                    }
                    val b = java[pid] ?: continue
                    when {
                        text.startsWith("Process:") -> b.process = text.removePrefix("Process:").substringBefore(",").trim()
                        b.kind == null && Regex("""^[\w.$]+(Exception|Error)\b""").containsMatchIn(text) -> {
                            b.kind = text.substringBefore(":").trim()
                            b.abort = text.substringAfter(":", "").trim().take(200).ifBlank { null }
                        }
                        text.startsWith("at ") || text.startsWith("Caused by") ->
                            if (b.frames.size < 40) b.frames += text
                    }
                }
            }
        }
        return (native.values + java.values).mapNotNull { b ->
            val p = b.process ?: return@mapNotNull null
            CrashEvent(b.time, p, b.kind ?: "?", b.abort, b.frames.toList())
        }
    }

    private fun parseTombstones(lines: List<String>): List<CrashEvent> {
        val out = mutableListOf<CrashEvent>()
        var b: Building? = null
        fun flush() {
            val cur = b ?: return
            val p = cur.process ?: return
            out += CrashEvent(cur.time, p, cur.kind ?: "?", cur.abort, cur.frames.toList())
        }
        for (line in lines) {
            when {
                line.startsWith("##T ") -> { flush(); b = null }
                line.startsWith("Timestamp:") -> {
                    flush()
                    b = Building(parseTombstoneTime(line.removePrefix("Timestamp:").trim()) ?: Instant.EPOCH)
                }
                else -> {
                    val cur = b ?: continue
                    procLine.find(line)?.let { cur.process = it.groupValues[1] }
                    if (line.startsWith("Cmdline:") && cur.process == null) cur.process = line.removePrefix("Cmdline:").trim()
                    signalLine.find(line)?.let { if (cur.kind == null) cur.kind = it.groupValues[1] }
                    if (line.startsWith("Abort message")) cur.abort = line.substringAfter(":").trim().trim('\'')
                    frameLine.find(line)?.let { if (cur.frames.size < 40) cur.frames += it.groupValues[1].trim() }
                }
            }
        }
        flush()
        return out
    }

    /** "2026-12-04 11:57:41.429950397+1100" */
    private fun parseTombstoneTime(raw: String): Instant? = runCatching {
        val m = Regex("""(\d{4}-\d{2}-\d{2}) (\d{2}:\d{2}:\d{2})(?:\.(\d+))?([+-]\d{4})""").find(raw) ?: return null
        val nanos = m.groupValues[3].padEnd(9, '0').take(9)
        val off = m.groupValues[4].let { it.substring(0, 3) + ":" + it.substring(3) }
        java.time.OffsetDateTime.parse("${m.groupValues[1]}T${m.groupValues[2]}.$nanos$off").toInstant()
    }.getOrNull()

    /** The crash buffer and the tombstones report the same crash; keep one per process+second. */
    private fun dedupe(events: List<CrashEvent>): List<CrashEvent> {
        val kept = mutableListOf<CrashEvent>()
        for (e in events.sortedBy { it.time }) {
            val dup = kept.any { k ->
                k.process == e.process && k.kind == e.kind &&
                    kotlin.math.abs(k.time.epochSecond - e.time.epochSecond) <= 3
            }
            if (!dup) kept += e
        }
        return kept
    }

    // ---- LSPosed logs -----------------------------------------------------

    private val lspTime = Regex("""^\[\s*(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?)""")

    private fun lspInstant(line: String): Instant? = lspTime.find(line)?.let {
        runCatching { LocalDateTime.parse(it.groupValues[1]).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
    }

    private fun parseSoftReboots(lines: List<String>): List<Instant> =
        lines.filter { "SoftReboot" in it || "emulating soft_reboot" in it }
            .mapNotNull(::lspInstant)
            .distinctBy { it.epochSecond / 30 }
            .sorted()

    // ---- LSPosed config ---------------------------------------------------

    private data class ModuleInfo(
        val packageName: String,
        val enabled: Boolean,
        val scope: Set<String>,
        val label: String,
        val nativeInit: Boolean,
        val nativeLibs: List<String>,
        val firstInstall: Instant?,
        val lastUpdate: Instant?,
    )

    private fun readModules(work: File): List<ModuleInfo> {
        val dbFile = File(work, "modules_config.db")
        if (!dbFile.isFile) throw DoctorException(t("没找到 LSPosed 的配置库（/data/adb/lspd/config）", "LSPosed config database not found"))
        val enabled = mutableSetOf<String>()
        val known = mutableSetOf<String>()
        val scopes = mutableMapOf<String, MutableSet<String>>()
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            val stateCols = columns(db, "modules_state")
            if (stateCols.isNotEmpty()) {
                // Newer schema: modules(module_pkg_name), modules_state(enabled), scope(module_pkg_name, app_pkg_name)
                db.rawQuery("SELECT module_pkg_name, enabled FROM modules_state WHERE user_id = 0", null).use { c ->
                    while (c.moveToNext()) {
                        known += c.getString(0)
                        if (c.getInt(1) == 1) enabled += c.getString(0)
                    }
                }
                db.rawQuery("SELECT module_pkg_name, app_pkg_name FROM scope WHERE user_id = 0", null).use { c ->
                    while (c.moveToNext()) scopes.getOrPut(c.getString(0)) { mutableSetOf() } += c.getString(1)
                }
            } else {
                // Older schema: modules(mid, module_pkg_name, enabled), scope(mid, app_pkg_name, user_id)
                val ids = mutableMapOf<Long, String>()
                db.rawQuery("SELECT mid, module_pkg_name, enabled FROM modules", null).use { c ->
                    while (c.moveToNext()) {
                        ids[c.getLong(0)] = c.getString(1)
                        known += c.getString(1)
                        if (c.getInt(2) == 1) enabled += c.getString(1)
                    }
                }
                db.rawQuery("SELECT mid, app_pkg_name FROM scope WHERE user_id = 0", null).use { c ->
                    while (c.moveToNext()) {
                        val pkg = ids[c.getLong(0)] ?: continue
                        scopes.getOrPut(pkg) { mutableSetOf() } += c.getString(1)
                    }
                }
            }
        } finally {
            db.close()
        }
        val pm = context.packageManager
        // Disabled modules stay in: the user may have switched the culprit off after the
        // crash already happened, and the report is about that crash.
        return known.filter { it in enabled || scopes[it].orEmpty().isNotEmpty() }.map { pkg ->
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            val app = info?.applicationInfo
            var nativeInit = false
            val libs = mutableListOf<String>()
            app?.sourceDir?.let { path ->
                runCatching {
                    ZipFile(path).use { zip ->
                        for (e in zip.entries()) {
                            val n = e.name
                            if (n == "assets/native_init" || n == "META-INF/xposed/native_init") nativeInit = true
                            if (n.startsWith("lib/") && n.endsWith(".so")) {
                                val lib = n.substringAfterLast('/')
                                if (lib !in libs) libs += lib
                            }
                        }
                    }
                }
            }
            ModuleInfo(
                packageName = pkg,
                enabled = pkg in enabled,
                scope = scopes[pkg].orEmpty().map { if (it == "android") "system" else it }.toSet(),
                label = app?.let { pm.getApplicationLabel(it).toString() } ?: pkg,
                nativeInit = nativeInit,
                nativeLibs = libs,
                firstInstall = info?.firstInstallTime?.let(Instant::ofEpochMilli),
                lastUpdate = info?.lastUpdateTime?.let(Instant::ofEpochMilli),
            )
        }
    }

    private fun columns(db: SQLiteDatabase, table: String): List<String> = runCatching {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1)) }
        }
    }.getOrDefault(emptyList())

    // ---- analysis ---------------------------------------------------------

    private fun analyze(
        events: List<CrashEvent>,
        lspLines: List<String>,
        softReboots: List<Instant>,
        safeMode: Boolean,
        safeNotes: List<String>,
        modules: List<ModuleInfo>,
    ): CrashReport {
        val now = Instant.now()
        val recent = events.filter { it.time.isAfter(now.minusSeconds(48 * 3600L)) }
        // The latest burst: everything within 30 minutes before the newest crash.
        val newest = recent.maxOfOrNull { it.time }
        val storm = if (newest == null) emptyList() else recent.filter { !it.time.isBefore(newest.minusSeconds(1800)) }
        val crashed = storm.map { it.packageName }.toSet()
        val signatures = storm.groupingBy { it.signature }.eachCount()
            .entries.sortedByDescending { it.value }.associate { it.key to it.value }
        val stormStart = storm.minOfOrNull { it.time }
        // Any burst inside the storm that began within 5 minutes after a soft reboot.
        val afterSoft = softReboots.any { s ->
            storm.any { e -> e.time.isAfter(s) && !e.time.isAfter(s.plusSeconds(300)) }
        }

        if (storm.isEmpty()) {
            return CrashReport(
                now, events, storm, crashed, signatures, false, softReboots, safeMode, safeNotes,
                emptyList(), emptyList(),
                t("最近 48 小时没有发现崩溃记录。", "No crashes in the last 48 hours."),
                modules.count { it.enabled },
            )
        }

        val stackText = storm.flatMap { e -> e.frames + listOfNotNull(e.abort, e.kind) }.joinToString("\n")
        val stormLsp = lspLines.filter { line ->
            val at = lspInstant(line) ?: return@filter false
            stormStart != null && !at.isBefore(stormStart.minusSeconds(120)) && !at.isAfter(newest!!.plusSeconds(60))
        }

        val scored = modules.map { m ->
            var score = 0.0
            val reasons = mutableListOf<String>()
            val covered = crashed.intersect(m.scope)
            if (crashed.isNotEmpty() && covered.isNotEmpty()) {
                val c = covered.size.toDouble() / crashed.size
                score += 45 * c
                reasons += if (covered.size == crashed.size) {
                    t("作用域覆盖了全部 ${crashed.size} 个崩溃进程", "Its scope covers all ${crashed.size} crashed processes")
                } else {
                    t("作用域覆盖了 ${covered.size}/${crashed.size} 个崩溃进程", "Scope covers ${covered.size}/${crashed.size} crashed processes")
                }
                if (covered.size == crashed.size && crashed.size >= 2) score += 10
            }
            val libHit = m.nativeLibs.firstOrNull { it in stackText }
            if (libHit != null) {
                score += 35
                reasons += t("崩溃栈里出现了它的原生库 $libHit", "Its native library $libHit appears in the crash stack")
            }
            val ns = namespace(m.packageName)
            if (m.packageName in stackText || (ns != null && ns in stackText)) {
                score += 30
                reasons += t("崩溃栈里出现了它的包名/类名", "Its package or classes appear in the crash stack")
            }
            if (m.nativeInit) {
                score += 12
                reasons += t("带原生 hook（native_init${libsNote(m.nativeLibs)}），能改 libc 等底层函数", "Ships a native hook (native_init${libsNote(m.nativeLibs)})")
            } else if (m.nativeLibs.isNotEmpty() && covered.isNotEmpty()) {
                score += 3
            }
            val errors = stormLsp.count { "[${m.packageName}," in it && " E/" in it }
            if (errors > 0 && covered.isNotEmpty()) {
                score += minOf(8, errors).toDouble()
                reasons += t("崩溃期间它在 LSPosed 日志里报了 $errors 条错误", "Logged $errors errors in LSPosed around the crashes")
            }
            val updated = m.lastUpdate
            if (updated != null && stormStart != null && !updated.isAfter(stormStart)) {
                val hours = (stormStart.epochSecond - updated.epochSecond) / 3600
                if (hours <= 48) {
                    score += 10
                    reasons += t("崩溃前 ${hours} 小时内刚安装/更新", "Installed/updated ${hours}h before the crashes")
                } else if (hours <= 24 * 7) {
                    score += 4
                    reasons += t("最近一周内安装/更新过", "Installed/updated within the last week")
                }
            }
            Triple(m, score, reasons) to covered
        }

        // Only one module explains every crashed process: that is the strongest single clue.
        val fullCover = scored.filter { it.second.size == crashed.size && crashed.isNotEmpty() }
        val ranked = scored.map { (t3, covered) ->
            var s = t3.second
            val reasons = t3.third.toMutableList()
            if (fullCover.size == 1 && fullCover.first().first.first == t3.first) {
                s += 10
                reasons.add(0, t("唯一一个作用域能解释所有崩溃的模块", "The only module whose scope explains every crash"))
            }
            if (!t3.first.enabled) {
                reasons += t("当前已停用：如果停用后不再崩溃，基本就是它", "Currently disabled: if crashes stopped since, this was it")
            }
            ModuleSuspect(
                packageName = t3.first.packageName,
                enabled = t3.first.enabled,
                label = t3.first.label,
                score = s.toInt().coerceIn(0, 100),
                reasons = reasons,
                coveredProcesses = covered,
                hasNativeHook = t3.first.nativeInit,
                lastUpdate = t3.first.lastUpdate,
            )
        }
            .filter { it.score > 0 && (it.coveredProcesses.isNotEmpty() || it.score >= 30) }
            .sortedByDescending { it.score }

        // Pairs that only together cover every crashed process.
        val partial = ranked.filter { it.coveredProcesses.isNotEmpty() && it.coveredProcesses.size < crashed.size }.take(8)
        val pairs = buildList {
            for (i in partial.indices) for (j in i + 1 until partial.size) {
                val a = partial[i]
                val b = partial[j]
                if ((a.coveredProcesses + b.coveredProcesses).containsAll(crashed) && fullCover.isEmpty()) {
                    add(a.label to b.label)
                }
            }
        }.take(3)

        val top = ranked.firstOrNull()
        val second = ranked.getOrNull(1)
        val verdict = when {
            top == null -> t(
                "崩溃的进程不在任何已启用模块的作用域里，可能不是 LSPosed 模块导致的。",
                "No enabled module is scoped to the crashed processes; LSPosed modules are probably not the cause.",
            )
            top.score >= 55 && (second == null || top.score - second.score >= 12) && !top.enabled -> t(
                "头号嫌疑：${top.label}（${top.packageName}），你已经停用了它。停用后如果不再崩溃，就是它；想继续用得等作者修复，或只关掉它的原生/字体类功能。",
                "Prime suspect: ${top.label} (${top.packageName}), already disabled. If the crashes stopped, it was this one.",
            )
            top.score >= 55 && (second == null || top.score - second.score >= 12) -> t(
                "头号嫌疑：${top.label}（${top.packageName}）。建议先在 LSPosed 里停用它再试。",
                "Prime suspect: ${top.label} (${top.packageName}). Disable it in LSPosed first.",
            )
            pairs.isNotEmpty() -> t(
                "单个模块解释不了全部崩溃，可能是模块冲突：${pairs.first().first} + ${pairs.first().second}。",
                "No single module explains every crash; likely a conflict: ${pairs.first().first} + ${pairs.first().second}.",
            )
            else -> t(
                "嫌疑不够集中：按排名从上往下逐个停用测试，最先试 ${top.label}。",
                "No clear culprit: disable the suspects one by one, starting with ${top.label}.",
            )
        } + if (afterSoft) {
            t(" 崩溃都发生在软重启之后，带原生 hook 的模块在软重启后重新注入时最容易出问题。", " The crashes began right after a soft reboot, where native-hook modules are most fragile.")
        } else {
            ""
        }

        return CrashReport(
            generatedAt = now,
            events = events,
            storm = storm,
            crashedPackages = crashed,
            signatures = signatures,
            afterSoftReboot = afterSoft,
            softReboots = softReboots,
            safeMode = safeMode,
            safeModeNotes = safeNotes,
            suspects = ranked.take(8),
            pairSuspects = pairs,
            verdict = verdict,
            enabledModules = modules.count { it.enabled },
        )
    }

    private fun libsNote(libs: List<String>): String =
        if (libs.isEmpty()) "" else ": " + libs.filterNot { it == "libdexkit.so" || it.startsWith("libandroidx") }.take(2).joinToString()

    /** The author's namespace (e.g. "com.rikumi"), long enough not to match everything. */
    private fun namespace(pkg: String): String? {
        val parts = pkg.split('.')
        if (parts.size < 3) return null
        val hostLike = parts[1] in setOf("github", "gitee", "gitlab", "codeberg")
        val n = if (hostLike) 3 else 2
        val ns = parts.take(n).joinToString(".")
        return ns.takeIf { it.length >= 8 && parts[0] !in setOf("android") && ns !in setOf("com.android", "com.google") }
    }
}

private fun normalizeFrame(frame: String): String =
    frame.replace(Regex("""\(BuildId: [0-9a-f]+\)"""), "").replace(Regex("""\s+"""), " ").trim().take(120)

private val isChinese: Boolean
    get() = Locale.getDefault().language == "zh"

internal fun t(zh: String, en: String): String = if (isChinese) zh else en

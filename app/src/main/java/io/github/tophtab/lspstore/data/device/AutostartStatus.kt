package io.github.tophtab.lspstore.data.device

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import io.github.tophtab.lspstore.data.install.installerCommandSucceeded
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The MIUI/HyperOS autostart switch, as far as the app can see it.
 *
 * When the switch is off, the system refuses the `JobScheduler` service that
 * runs [io.github.tophtab.lspstore.data.update.UpdateCheckWorker], so the
 * periodic check only runs while the app is alive. MIUI records the switch as
 * the hidden app-op `10008`; other ROMs have no such op and no such limit, so
 * they always report enabled.
 *
 * MIUI's own `AutoStartManagerService` accepts only
 * [AppOpsManager.MODE_ALLOWED]. A switch the user never touched reads
 * [AppOpsManager.MODE_DEFAULT], which resolves to the op's default mode, and
 * MIUI denies `10008` by default. Treating every mode but
 * [AppOpsManager.MODE_IGNORED] as on therefore reported an off switch as on
 * and skipped both the root repair and the manual warning.
 */
class AutostartStatus(private val context: Context) {

    /** Serializes the root repair so two callers cannot prompt su twice. */
    private val enableLock = Mutex()

    /**
     * True only when MIUI/HyperOS verifiably allows autostart. An unreadable
     * switch counts as off, so the caller warns instead of promising a
     * periodic job the system may refuse.
     */
    fun isEnabled(): Boolean {
        if (!isMiui()) return true
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = runCatching {
            // The op-number overload is hidden from the SDK but present in the
            // framework (it predates the string overload). AOSP answers unknown
            // ops with MODE_ERRORED; MIUI records allow, ignore or default for
            // 10008.
            val check = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
            check.invoke(appOps, MIUI_AUTOSTART_OP, Process.myUid(), context.packageName) as Int
        }.getOrNull() ?: return false
        return allowsAutostart(mode)
    }

    /**
     * Flips MIUI/HyperOS autostart back on through root.
     *
     * The system switch is the same hidden app-op [MIUI_AUTOSTART_OP], so
     * `cmd appops set` changes exactly what the settings page toggles. This is
     * only called after the user opted into automatic root installs, which
     * already grants root; without root there is no way to bypass the gate.
     *
     * @return whether autostart is enabled afterwards.
     */
    suspend fun ensureEnabled(): Boolean = enableLock.withLock {
        if (isEnabled()) return@withLock true
        val packageName = context.packageName
        // The same form MIUI's own tooling uses. The recheck below rejects a
        // command that silently targeted another user or an unknown op.
        val command = "cmd appops set ${shellQuote(packageName)} $MIUI_AUTOSTART_OP allow"
        // A missing su or a denied prompt leaves autostart off; the caller
        // falls back to its manual warning.
        try {
            installerCommandSucceeded(
                command = listOf("su", "-c", command),
                logDirectory = context.cacheDir,
                timeoutMs = ROOT_TIMEOUT_MS,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Best effort: a missing cache file or shell failure is a no-op.
        }
        isEnabled()
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * The MIUI framework, not the hardware vendor: a Xiaomi phone running an
     * AOSP-based ROM also reports `Xiaomi` as its manufacturer but has neither
     * the autostart switch nor op `10008`.
     */
    private fun isMiui(): Boolean =
        runCatching { Class.forName("miui.os.Build") }.isSuccess ||
            systemProperty("ro.miui.ui.version.name").isNotEmpty() ||
            systemProperty("ro.mi.os.version.name").isNotEmpty()

    private fun systemProperty(key: String): String =
        runCatching {
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java)
                .invoke(null, key) as? String
        }.getOrNull().orEmpty()

    companion object {
        /** MIUI's `OP_AUTO_START`; absent from AOSP. */
        private const val MIUI_AUTOSTART_OP = 10008

        /** Bounds a stuck root prompt; a granted su answers immediately. */
        private const val ROOT_TIMEOUT_MS = 15_000L

        /**
         * MIUI accepts only an explicit allow. An untouched switch reads
         * [AppOpsManager.MODE_DEFAULT], an unknown op reads
         * [AppOpsManager.MODE_ERRORED], and a failed read has no mode at all;
         * all three are off.
         */
        internal fun allowsAutostart(mode: Int?): Boolean =
            mode == AppOpsManager.MODE_ALLOWED
    }
}

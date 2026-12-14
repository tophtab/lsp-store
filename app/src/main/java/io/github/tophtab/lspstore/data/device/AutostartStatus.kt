package io.github.tophtab.lspstore.data.device

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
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
 */
class AutostartStatus(private val context: Context) {

    /** Serializes the root repair so two callers cannot prompt su twice. */
    private val enableLock = Mutex()

    /** False only when MIUI/HyperOS explicitly denies autostart. */
    fun isEnabled(): Boolean {
        if (!isMiui()) return true
        return runCatching {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return true
            // The op-number overload is hidden from the SDK but present in the
            // framework (it predates the string overload). AOSP answers unknown
            // ops with MODE_ERRORED; MIUI records allow or ignore for 10008.
            // Anything but an explicit ignore counts as on, so a ROM reporting
            // MODE_DEFAULT does not produce a false warning.
            val check = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
            val mode = check.invoke(appOps, MIUI_AUTOSTART_OP, Process.myUid(), context.packageName) as Int
            mode != AppOpsManager.MODE_IGNORED
        }.getOrDefault(true)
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

    /**
     * Turns MIUI/HyperOS autostart back off through root once no scheduled job
     * in the app needs it.
     *
     * The off state is [AppOpsManager.MODE_IGNORED]; `deny` maps to a different
     * mode that [isEnabled] still counts as on. Other ROMs have no switch, so
     * there is nothing to turn off.
     *
     * @return whether autostart is off afterwards.
     */
    suspend fun disable(): Boolean = enableLock.withLock {
        if (!isMiui() || !isEnabled()) return@withLock true
        val packageName = context.packageName
        val command = "cmd appops set ${shellQuote(packageName)} $MIUI_AUTOSTART_OP ignore"
        // A missing su or a denied prompt leaves autostart on; the setting is
        // only an optimisation here, so the failure stays silent.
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
        !isEnabled()
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun isMiui(): Boolean =
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            runCatching { Class.forName("miui.os.Build") }.isSuccess

    private companion object {
        /** MIUI's `OP_AUTO_START`; absent from AOSP. */
        const val MIUI_AUTOSTART_OP = 10008

        /** Bounds a stuck root prompt; a granted su answers immediately. */
        const val ROOT_TIMEOUT_MS = 15_000L
    }
}

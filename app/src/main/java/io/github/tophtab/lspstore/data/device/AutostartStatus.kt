package io.github.tophtab.lspstore.data.device

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process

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

    private fun isMiui(): Boolean =
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            runCatching { Class.forName("miui.os.Build") }.isSuccess

    private companion object {
        /** MIUI's `OP_AUTO_START`; absent from AOSP. */
        const val MIUI_AUTOSTART_OP = 10008
    }
}

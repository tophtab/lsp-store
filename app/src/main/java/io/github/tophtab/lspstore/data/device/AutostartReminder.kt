package io.github.tophtab.lspstore.data.device

import android.os.Build
import java.util.Locale

/**
 * Whether this ROM gates background self-start behind a vendor switch.
 *
 * AOSP (Pixel included) has no such switch: WorkManager re-registers its
 * periodic work from its own boot receiver, so there is nothing to enable.
 * MIUI/HyperOS, vivo, OPPO and similar ROMs add the switch and refuse
 * `JobScheduler` work while it is off, so only those get the manual reminder.
 */
class AutostartReminder {
    private val manufacturer = Build.MANUFACTURER
    private val miuiFramework = detectMiuiFramework()

    fun shouldRemind(): Boolean = hasVendorAutostartGate(manufacturer, miuiFramework)

    /**
     * The MIUI framework, not the hardware vendor: a Xiaomi phone running an
     * AOSP-based ROM also reports `Xiaomi` as its manufacturer but has neither
     * the autostart switch nor MIUI's settings page.
     */
    private fun detectMiuiFramework(): Boolean =
        runCatching { Class.forName("miui.os.Build", false, javaClass.classLoader) }.isSuccess ||
            systemProperty("ro.miui.ui.version.name").isNotEmpty() ||
            systemProperty("ro.mi.os.version.name").isNotEmpty()

    private fun systemProperty(key: String): String =
        runCatching {
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java)
                .invoke(null, key) as? String
        }.getOrNull().orEmpty()

    companion object {
        /**
         * Vendors whose ROM ships a user-facing autostart/background-start
         * manager. Xiaomi is matched by [detectMiuiFramework] instead: adding
         * the manufacturer here would remind AOSP ROMs on Xiaomi hardware.
         */
        private val VENDOR_AUTOSTART_MANAGERS = setOf(
            "vivo", "iqoo",
            "oppo", "oneplus", "realme",
            "huawei", "honor",
            "meizu", "lenovo",
            "nubia", "zte",
            "tecno", "infinix", "itel",
        )

        internal fun hasVendorAutostartGate(manufacturer: String?, miuiFramework: Boolean): Boolean {
            if (miuiFramework) return true
            val vendor = manufacturer?.trim()?.lowercase(Locale.ROOT) ?: return false
            return vendor in VENDOR_AUTOSTART_MANAGERS
        }
    }
}

package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.AutostartReminder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only ROMs that actually expose a background autostart switch get the reminder. */
class AutostartReminderTest {

    @Test
    fun aospDevicesStayQuiet() {
        assertFalse(AutostartReminder.hasVendorAutostartGate("Google", miuiFramework = false))
        assertFalse(AutostartReminder.hasVendorAutostartGate("motorola", miuiFramework = false))
        assertFalse(AutostartReminder.hasVendorAutostartGate("samsung", miuiFramework = false))
        assertFalse(AutostartReminder.hasVendorAutostartGate(null, miuiFramework = false))
    }

    @Test
    fun miuiAndHyperOsAreRecognisedOnAnyManufacturer() {
        assertTrue(AutostartReminder.hasVendorAutostartGate("Xiaomi", miuiFramework = true))
        assertTrue(AutostartReminder.hasVendorAutostartGate("unknown", miuiFramework = true))
    }

    @Test
    fun xiaomiHardwareOnAnAospRomIsNotTreatedAsMiui() {
        assertFalse(AutostartReminder.hasVendorAutostartGate("Xiaomi", miuiFramework = false))
    }

    @Test
    fun vendorRomsWithAnAutostartManagerAreReminded() {
        listOf(
            "vivo", "iQOO",
            "OPPO", "OnePlus", "realme",
            "HUAWEI", "HONOR",
            "Meizu", "Lenovo",
            "nubia", "ZTE",
            "TECNO", "Infinix", "itel",
        ).forEach { manufacturer ->
            assertTrue(manufacturer, AutostartReminder.hasVendorAutostartGate(manufacturer, miuiFramework = false))
        }
    }

    @Test
    fun manufacturerMatchingIgnoresCaseAndSurroundingSpace() {
        assertTrue(AutostartReminder.hasVendorAutostartGate("  Oppo ", miuiFramework = false))
    }
}

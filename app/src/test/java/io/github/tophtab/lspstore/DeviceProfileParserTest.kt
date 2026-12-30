package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.AutostartReminder
import io.github.tophtab.lspstore.data.device.lsposedApiFor
import io.github.tophtab.lspstore.data.device.parseGetprop
import io.github.tophtab.lspstore.data.device.parseVendorOs
import io.github.tophtab.lspstore.data.device.vectorApiFor
import io.github.tophtab.lspstore.domain.variant.VendorOs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileParserTest {
    @Test
    fun parsesGetpropDump() {
        val raw =
            """
            [ro.mi.os.version.name]: [OS3.0]
            [ro.build.version.sdk]: [36]
            [ro.product.cpu.abi]: [arm64-v8a]
            """.trimIndent()
        val props = parseGetprop(raw)
        assertEquals("OS3.0", props["ro.mi.os.version.name"])
        assertEquals("arm64-v8a", props["ro.product.cpu.abi"])
    }

    @Test
    fun hyperOsFromMiPropertyWins() {
        val vendor =
            parseVendorOs(
                mapOf("ro.mi.os.version.name" to "OS3.0", "ro.miui.ui.version.name" to "V14"),
                incremental = null,
            )
        assertEquals(VendorOs.Family.HYPEROS, vendor?.family)
        assertEquals(3, vendor?.major)
    }

    @Test
    fun hyperOsFromIncrementalFallback() {
        val vendor = parseVendorOs(emptyMap(), incremental = "OS3.0.2.0.WOCCNXM")
        assertEquals(VendorOs.Family.HYPEROS, vendor?.family)
        assertEquals(3, vendor?.major)
    }

    @Test
    fun miuiAndColorOs() {
        assertEquals(
            VendorOs.Family.MIUI,
            parseVendorOs(mapOf("ro.miui.ui.version.name" to "V14"), null)?.family,
        )
        assertEquals(
            14,
            parseVendorOs(mapOf("ro.miui.ui.version.name" to "V14"), null)?.major,
        )
        assertEquals(
            VendorOs.Family.COLOROS,
            parseVendorOs(mapOf("ro.build.version.oplusrom" to "V15.0.1"), null)?.family,
        )
        assertEquals(
            15,
            parseVendorOs(mapOf("ro.build.version.oplusrom" to "V15.0.1"), null)?.major,
        )
    }

    @Test
    fun oneUiBuildNumbers() {
        val eight = parseVendorOs(mapOf("ro.build.version.oneui" to "80000"), null)
        assertEquals(VendorOs.Family.ONEUI, eight?.family)
        assertEquals(8, eight?.major)

        val sixOne = parseVendorOs(mapOf("ro.build.version.oneui" to "60100"), null)
        assertEquals(6, sixOne?.major)
    }

    @Test
    fun unknownVendorStaysNull() {
        assertNull(parseVendorOs(emptyMap(), incremental = "RQ3A.211001.001"))
    }

    @Test
    fun lsposedApiMapping() {
        assertNull(lsposedApiFor(null))
        assertNull(lsposedApiFor("manager"))
        assertEquals(93, lsposedApiFor("1.8.6"))
        assertEquals(93, lsposedApiFor("0.9.0"))
        assertEquals(100, lsposedApiFor("1.9.2"))
        // 1.10 and 1.11 still build against libxposed API 100.
        assertEquals(100, lsposedApiFor("1.10.2"))
        assertEquals(100, lsposedApiFor("1.11.0"))
        assertEquals(102, lsposedApiFor("2.0.1-beta"))
    }

    @Test
    fun vectorApiMapping() {
        assertNull(vectorApiFor(null))
        assertNull(vectorApiFor("manager"))
        assertEquals(100, vectorApiFor("1.11.0"))
        assertEquals(100, vectorApiFor("2.0"))
        assertEquals(101, vectorApiFor("2.1"))
        assertEquals(102, vectorApiFor("2.2"))
        assertEquals(102, vectorApiFor("2.10"))
        assertEquals(102, vectorApiFor("3.0.0"))
        assertEquals(102, vectorApiFor("3.1.2"))
    }

    @Test
    fun autostartReminderMatchesOnlyVendorRomsWithAutostartGate() {
        listOf("Google", "motorola", "samsung", "Xiaomi", null).forEach {
            assertFalse("$it", AutostartReminder.hasVendorAutostartGate(it, miuiFramework = false))
        }
        assertTrue(AutostartReminder.hasVendorAutostartGate("Xiaomi", miuiFramework = true))
        assertTrue(AutostartReminder.hasVendorAutostartGate("unknown", miuiFramework = true))
        listOf(
            "vivo",
            "iQOO",
            "OPPO",
            "  Oppo ",
            "OnePlus",
            "realme",
            "HUAWEI",
            "HONOR",
            "Meizu",
            "Lenovo",
            "nubia",
            "ZTE",
            "TECNO",
            "Infinix",
            "itel",
        ).forEach { assertTrue(it, AutostartReminder.hasVendorAutostartGate(it, miuiFramework = false)) }
    }
}

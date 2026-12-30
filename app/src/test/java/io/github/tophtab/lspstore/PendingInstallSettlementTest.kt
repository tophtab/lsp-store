package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.usecase.PendingSettlement
import io.github.tophtab.lspstore.domain.usecase.checkPendingInstalls
import io.github.tophtab.lspstore.domain.usecase.pendingInstallLanded
import io.github.tophtab.lspstore.domain.usecase.settlePendingInstall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PendingInstallSettlementTest {
    private fun pending(
        versionCode: Long = 11L,
        createdAt: Long = 1_000L,
    ) = uiPending("com.example.module", versionCode = versionCode, createdAt = createdAt)

    private fun installed(
        versionCode: Long = 11L,
        lastUpdateTime: Long = 0L,
    ) = uiInstalled("com.example.module", code = versionCode, name = "1.1", updatedAt = lastUpdateTime)

    @Test
    fun versionCodeAndTimestampRulesForLegacyPending() {
        assertTrue(pendingInstallLanded(pending(11L), 12L, 0L))
        assertFalse(pendingInstallLanded(pending(11L), 10L, 2_000L))
        assertFalse(pendingInstallLanded(pending(11L, createdAt = 1_000L), 11L, 500L))
        assertTrue(pendingInstallLanded(pending(11L, createdAt = 1_000L), 11L, 1_000L))
        assertTrue(pendingInstallLanded(pending(11L, createdAt = 1_000L), 11L, 2_000L))
        assertFalse(pendingInstallLanded(pending(11L), 11L, null))
        assertTrue(pendingInstallLanded(pending(0L), 3L, 0L))
        assertFalse(pendingInstallLanded(pending(0L), null, null))

        // Whole-second truncation tolerance while still requiring > previousLastUpdateTime.
        val entry = pending(10L, createdAt = 10_950L).copy(previousLastUpdateTime = 5_000L)
        assertTrue(pendingInstallLanded(entry, 10L, 10_000L, "1.1"))
        assertFalse(pendingInstallLanded(entry, 10L, 9_999L, "1.1"))
        assertFalse(pendingInstallLanded(entry.copy(previousLastUpdateTime = 10_000L), 10L, 10_000L, "1.1"))
    }

    @Test
    fun targetedAndUnreadablePendingRules() {
        val target = uiTarget("4571-2.10", apkPackage = "com.example.module", apkCode = 4559, apkName = "2.10")
        val entry = uiPending("com.example.module", "repo", 4559, "2.10", createdAt = 1793577600000L, previousLastUpdateTime = 10L, target = target)
        val landedAt = 1793577601000L
        assertFalse(pendingInstallLanded(entry, 4559, 10, "2.10"))
        assertFalse(pendingInstallLanded(entry, 4571, landedAt, "2.10"))
        assertFalse(pendingInstallLanded(entry, 4559, landedAt, "other"))
        assertTrue(pendingInstallLanded(entry.copy(previousLastUpdateTime = 100), 4559, landedAt, "2.10"))

        val unreadable = entry.copy(target = target.copy(apkPackageName = null, apkVersionCode = null, apkVersionName = null))
        assertFalse(pendingInstallLanded(unreadable, 99, 10, "other"))
        assertTrue(pendingInstallLanded(unreadable, 99, landedAt, "other"))
    }

    @Test
    fun settlePendingInstallAbandonAndForegroundMatrix() {
        assertEquals(PendingSettlement.ABANDONED, settlePendingInstall(pending(11L, 1_000L), installed(10L), 62_000L, 60_000L))
        assertEquals(PendingSettlement.PENDING, settlePendingInstall(pending(11L, 1_000L), installed(10L), 121_000L, 60_000L, allowAbandonment = false))
        assertEquals(PendingSettlement.LANDED, settlePendingInstall(pending(11L, 1_000L), installed(11L, 120_000L), 121_000L, 60_000L, allowAbandonment = false))
        assertEquals(PendingSettlement.LANDED, settlePendingInstall(pending(11L, 1_000L), installed(11L, 1_500L), 100_000L, 60_000L))
        assertEquals(PendingSettlement.PENDING, settlePendingInstall(pending(11L), null, 2_000L, 60_000L))
        assertEquals(PendingSettlement.ABANDONED, settlePendingInstall(pending(11L), null, 100_000L, 60_000L))
        assertEquals(PendingSettlement.PENDING, settlePendingInstall(pending(11L, createdAt = 0L), installed(10L), Long.MAX_VALUE / 2, 60_000L))
    }

    @Test
    fun checkPendingInstallsDeduplicatesIsolatesFailuresAndPropagatesCancellation() =
        runBlocking {
            val queried = mutableListOf<String>()
            val entries = listOf(uiPending("renamed", versionCode = 2), uiPending("direct", versionCode = 2), uiPending("renamed", versionCode = 2))
            val checks =
                checkPendingInstalls(entries, {
                    queried += it
                    uiInstalled(it, code = 2, updatedAt = 2_000)
                }, 3_000, 1_000, true)
            assertEquals(listOf("renamed", "direct"), queried)
            assertTrue(checks.all { it.readable && it.settlement == PendingSettlement.LANDED })

            val mixed =
                checkPendingInstalls(
                    listOf(uiPending("failed", versionCode = 2), uiPending("landed", versionCode = 2), uiPending("missing", versionCode = 2)),
                    {
                        when (it) {
                            "failed" -> throw IOException("PackageManager unavailable")
                            "missing" -> null
                            else -> uiInstalled(it, code = 2, updatedAt = 2_000)
                        }
                    },
                    10_000,
                    1_000,
                    true,
                )
            assertEquals(listOf(PendingSettlement.PENDING, PendingSettlement.LANDED, PendingSettlement.ABANDONED), mixed.map { it.settlement })
            assertEquals(listOf(false, true, true), mixed.map { it.readable })

            assertThrows(CancellationException::class.java) {
                runBlocking { checkPendingInstalls(listOf(uiPending("c")), { throw CancellationException() }, 3_000, 1_000, true) }
            }
            Unit
        }
}

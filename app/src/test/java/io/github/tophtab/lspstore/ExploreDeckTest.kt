package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.repository.ExploreRepositoryImpl
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreDeck
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.Module
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreDeckTest {
    private fun module(
        name: String,
        date: String? = null,
        summary: String? = null,
        stars: Int = 0,
    ) = uiModule(
        packageName = "dev.$name",
        title = name,
        summary = summary,
        stars = stars,
        latest = date?.let { "1-1" },
        latestTime = date,
    )

    @Test
    fun `fresh build excludes installed ignored keyword-hidden favourites and cooling-down modules`() {
        val now = 1_800_000_000_000L
        val keep = module("Keep", "2026-03-01T00:00:00Z", "Utility")
        val expired = module("Expired", "2026-02-01T00:00:00Z", "Utility")
        val installed = module("Installed", "2026-03-05T00:00:00Z")
        val ignored = module("Ignored", "2026-03-06T00:00:00Z")
        val keywordHidden = module("HyperHelper", "2026-03-07T00:00:00Z", "HyperOS tweaks")
        val fav = module("Favourite", "2026-03-08T00:00:00Z")
        val cooling = module("Cooling", "2026-03-09T00:00:00Z")

        val seenAt =
            mapOf(
                cooling.packageName to now - 6L * ExploreCooldown.DAY_MILLIS,
                expired.packageName to now - 7L * ExploreCooldown.DAY_MILLIS,
            )

        val deck =
            ExploreDeck.buildFresh(
                index = listOf(expired, installed, ignored, keywordHidden, fav, cooling, keep),
                hidden =
                    HiddenModules(
                        packages = setOf(ignored.packageName),
                        keywords = listOf("HyperOS"),
                    ),
                installedPackages = setOf(installed.packageName),
                favouritePackages = setOf(fav.packageName),
                seenAtMillis = seenAt,
                cooldownDays = 7,
                nowMillis = now,
            )

        assertEquals(listOf(keep, expired), deck)
    }

    @Test
    fun `changing cooldown days immediately changes eligibility`() {
        val now = 1_800_000_000_000L
        val fourDaysAgo = module("FourDays", "2026-03-01T00:00:00Z")
        val seenAt = mapOf(fourDaysAgo.packageName to now - 4L * ExploreCooldown.DAY_MILLIS)

        val hiddenAt7 =
            ExploreDeck.buildFresh(
                index = listOf(fourDaysAgo),
                hidden = HiddenModules(),
                installedPackages = emptySet(),
                favouritePackages = emptySet(),
                seenAtMillis = seenAt,
                cooldownDays = 7,
                nowMillis = now,
            )
        assertTrue(hiddenAt7.isEmpty())

        val visibleAt3 =
            ExploreDeck.buildFresh(
                index = listOf(fourDaysAgo),
                hidden = HiddenModules(),
                installedPackages = emptySet(),
                favouritePackages = emptySet(),
                seenAtMillis = seenAt,
                cooldownDays = 3,
                nowMillis = now,
            )
        assertEquals(listOf(fourDaysAgo), visibleAt3)
    }

    @Test
    fun `frozen snapshot keeps order serves live metadata and counts newly available modules`() {
        val now = 1_800_000_000_000L
        val aUpdated = module("A", "2026-03-01T00:00:00Z", stars = 99)
        val bUpdated = module("B", "2026-03-10T00:00:00Z", stars = 50)
        val newcomer = module("Newcomer", "2026-03-11T00:00:00Z")
        val coolingNewcomer = module("CoolingNewcomer", "2026-03-12T00:00:00Z")
        val ignoredNewcomer = module("IgnoredNewcomer", "2026-03-13T00:00:00Z")

        val shelves =
            ExploreDeck.resolveSnapshot(
                index = listOf(ignoredNewcomer, coolingNewcomer, newcomer, bUpdated, aUpdated),
                // Frozen order had A before B, plus a removed package "dev.Gone".
                snapshotPackages = listOf("dev.A", "dev.Gone", "dev.B"),
                hidden = HiddenModules(packages = setOf(ignoredNewcomer.packageName)),
                installedPackages = emptySet(),
                favouritePackages = emptySet(),
                seenAtMillis = mapOf(coolingNewcomer.packageName to now - 1_000L),
                cooldownDays = 7,
                nowMillis = now,
            )

        assertEquals(listOf(aUpdated, bUpdated), shelves.recentlyUpdated)
        assertEquals(listOf(aUpdated, bUpdated), shelves.mostStarred)
        assertEquals(99, shelves.recentlyUpdated.first().stars)
    }

    @Test
    fun `frozen snapshot derives most-starred shelf from the same frozen pool`() {
        val now = 1_800_000_000_000L
        val recentLowStars = module("Recent", "2026-03-10T00:00:00Z", stars = 10)
        val olderHighStars = module("Popular", "2026-03-01T00:00:00Z", stars = 500)
        val outsideSnapshot = module("Newcomer", "2026-03-12T00:00:00Z", stars = 999)

        val shelves =
            ExploreDeck.resolveSnapshot(
                index = listOf(outsideSnapshot, recentLowStars, olderHighStars),
                snapshotPackages = listOf(recentLowStars.packageName, olderHighStars.packageName),
                hidden = HiddenModules(),
                installedPackages = emptySet(),
                favouritePackages = emptySet(),
                seenAtMillis = emptyMap(),
                cooldownDays = 7,
                nowMillis = now,
            )

        assertEquals(listOf(recentLowStars, olderHighStars), shelves.recentlyUpdated)
        assertEquals(listOf(olderHighStars, recentLowStars), shelves.mostStarred)
    }

    @Test
    fun `session-kept modules stay in place when opened unless explicitly ignored`() {
        val now = 1_800_000_000_000L
        val opened = module("Opened", "2026-03-01T00:00:00Z")
        val openedAndIgnored = module("OpenedIgnored", "2026-03-02T00:00:00Z")
        val fresh = module("Fresh", "2026-03-03T00:00:00Z")

        val shelves =
            ExploreDeck.resolveSnapshot(
                index = listOf(opened, openedAndIgnored, fresh),
                snapshotPackages = listOf(opened.packageName, openedAndIgnored.packageName, fresh.packageName),
                hidden = HiddenModules(packages = setOf(openedAndIgnored.packageName)),
                installedPackages = emptySet(),
                favouritePackages = setOf(opened.packageName),
                seenAtMillis =
                    mapOf(
                        opened.packageName to now,
                        openedAndIgnored.packageName to now,
                    ),
                sessionKeptPackages = setOf(opened.packageName, openedAndIgnored.packageName),
                cooldownDays = 7,
                nowMillis = now,
            )

        assertEquals(listOf(opened, fresh), shelves.recentlyUpdated)
    }

    @Test
    fun `anchor resolution lands on exact item or falls forward then backward when filtered out`() {
        val snapshot = listOf("dev.1", "dev.2", "dev.3", "dev.4", "dev.5")

        // Exact match.
        assertEquals(
            1,
            ExploreDeck.resolveAnchorIndex(snapshot, listOf("dev.1", "dev.3", "dev.5"), "dev.3"),
        )

        // Anchor was opened and filtered out: advance to the next surviving snapshot module.
        assertEquals(
            1,
            ExploreDeck.resolveAnchorIndex(snapshot, listOf("dev.1", "dev.4", "dev.5"), "dev.2"),
        )

        // Anchor was at the end and filtered out: fall back to the nearest surviving item before it.
        assertEquals(
            1,
            ExploreDeck.resolveAnchorIndex(snapshot, listOf("dev.1", "dev.3"), "dev.5"),
        )

        // Missing / unknown anchor or empty list starts at 0.
        assertEquals(0, ExploreDeck.resolveAnchorIndex(snapshot, listOf("dev.1", "dev.2"), null))
        assertEquals(0, ExploreDeck.resolveAnchorIndex(snapshot, listOf("dev.1", "dev.2"), "dev.unknown"))
        assertEquals(0, ExploreDeck.resolveAnchorIndex(snapshot, emptyList(), "dev.1"))
    }

    @Test
    fun `cooldown normalization and pruning stay within bounds`() {
        assertEquals(ExploreCooldown.MIN_DAYS, ExploreCooldown.normalize(0))
        assertEquals(ExploreCooldown.MIN_DAYS, ExploreCooldown.normalize(-5))
        assertEquals(ExploreCooldown.MAX_DAYS, ExploreCooldown.normalize(999))
        assertEquals(14, ExploreCooldown.normalize(14))

        val now = 2_000_000_000_000L
        val kept = now - 10L * ExploreCooldown.DAY_MILLIS
        val expired = now - (ExploreCooldown.MAX_DAYS + 1L) * ExploreCooldown.DAY_MILLIS
        val pruned =
            ExploreDeck.pruneExpired(
                mapOf("a" to kept, "b" to expired, "c" to 0L),
                now,
            )
        assertEquals(mapOf("a" to kept), pruned)
    }

    @Test
    fun `seenAt and snapshot serialization round trips skip malformed or duplicate entries`() {
        val raw = ExploreRepositoryImpl.encodeSeenAt(mapOf("dev.a" to 1234L, "dev.b" to 5678L))
        val decoded = ExploreRepositoryImpl.decodeSeenAt("$raw\nbadline\n=999\ndev.c=abc\ndev.d=-1")
        assertEquals(mapOf("dev.a" to 1234L, "dev.b" to 5678L), decoded)
        assertFalse(ExploreDeck.isCoolingDown(null, 10_000L, 7))
        assertFalse(ExploreDeck.isCoolingDown(0L, 10_000L, 7))

        val rawSnapshot =
            ExploreRepositoryImpl.encodeSnapshotPackages(
                listOf("dev.a", " ", "dev.b", "dev.a", " dev.c "),
            )
        assertEquals(
            listOf("dev.a", "dev.b", "dev.c"),
            ExploreRepositoryImpl.decodeSnapshotPackages("$rawSnapshot\n\ndev.b"),
        )
    }

    @Test
    fun `resolveSnapshot reuses prebuilt byPackage map without scanning index`() {
        val now = 1_800_000_000_000L
        val a = module("A", "2026-03-10T00:00:00Z", stars = 10)
        val b = module("B", "2026-03-01T00:00:00Z", stars = 500)
        val byPackage = mapOf(a.packageName to a, b.packageName to b)
        val uniterableIndex =
            object : AbstractList<Module>() {
                override val size: Int get() = throw AssertionError("index should not be scanned when byPackage is supplied")

                override fun get(index: Int): Module = throw AssertionError("index should not be scanned when byPackage is supplied")
            }

        val shelves =
            ExploreDeck.resolveSnapshot(
                index = uniterableIndex,
                snapshotPackages = listOf(a.packageName, b.packageName),
                hidden = HiddenModules(),
                installedPackages = emptySet(),
                favouritePackages = emptySet(),
                seenAtMillis = emptyMap(),
                cooldownDays = 7,
                nowMillis = now,
                byPackage = byPackage,
            )

        assertEquals(listOf(a, b), shelves.recentlyUpdated)
        assertEquals(listOf(b, a), shelves.mostStarred)
    }
}

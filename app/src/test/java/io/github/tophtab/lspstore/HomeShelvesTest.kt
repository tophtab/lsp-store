package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelvesTest {
    private fun module(
        name: String,
        stars: Int = 0,
        date: String? = null,
        summary: String? = null,
        pkg: String = "dev.$name",
    ) = uiModule(packageName = pkg, title = name, summary = summary, stars = stars, latest = date?.let { "1-1" }, latestTime = date)

    @Test
    fun `shelves preserve publication ordering star ties and zero star modules`() {
        val old = module("Bravo", 10, "2026-01-01T00:00:00Z")
        val fresh = module("Alpha", 10, "2026-02-01T00:00:00Z")
        val unpublished = module("Zero", 0)
        val shelves = HomeShelves.build(listOf(old, unpublished, fresh), HiddenModules())
        assertEquals(listOf(fresh, old, unpublished), shelves.recentlyUpdated)
        assertEquals(listOf(fresh, old, unpublished), shelves.mostStarred)
        assertEquals(HomeShelves(), HomeShelves.build(emptyList(), HiddenModules()))
    }

    @Test
    fun `search filters publication order requires all terms and honours hidden rules`() {
        val old = module("Alpha", 100, "2026-01-01T00:00:00Z", "TOOLS")
        val fresh = module("Beta", 0, "2026-02-01T00:00:00Z", "tools")
        val hidden = module("Hidden", 1000, "2026-03-01T00:00:00Z", "tools")
        val shelves = HomeShelves.build(listOf(old, hidden, fresh), HiddenModules(packages = setOf(hidden.packageName)))
        assertEquals(listOf(fresh, old), shelves.search("  Tools  "))
        assertEquals(listOf(fresh), shelves.search("DEV.BETA"))
        assertEquals(listOf(old), shelves.search("alpha"))
        assertTrue(shelves.search(" ").isEmpty())
        assertTrue(shelves.search("hidden").isEmpty())

        val douyin = module("Douyin Helper", 10, "2026-01-01T00:00:00Z", "抖音 视频工具")
        val wechat = module("WeChat", 5, "2026-01-02T00:00:00Z", "微信")
        val multi = HomeShelves.build(listOf(douyin, wechat), HiddenModules())
        assertEquals(listOf(douyin), multi.search("douyin 抖音"))
        assertEquals(listOf(douyin), multi.search(" \u3000抖音\tdev.douyin "))
        assertTrue(multi.search("抖音 微信").isEmpty())
    }

    @Test
    fun `hidden modules match packages and multi-term keywords across title package and summary`() {
        val byTitle = module("Douyin Helper")
        val byPkg = module("Helper", pkg = "com.ss.android.ugc.aweme")
        val bySummary = module("Helper", summary = "抖音 视频工具")
        assertTrue(HiddenModules(keywords = listOf("  douyin ")).hides(byTitle))
        assertTrue(HiddenModules(keywords = listOf("UGC")).hides(byPkg))
        assertTrue(HiddenModules(keywords = listOf("抖音 视频")).hides(bySummary))
        assertFalse(HiddenModules(keywords = listOf("抖音 微信")).hides(bySummary))
        assertFalse(HiddenModules(keywords = listOf("", "   ")).hides(byTitle))

        val old = module("Alpha", 100, "2026-01-01T00:00:00Z", "Tools")
        val fresh = module("Beta", 0, "2026-02-01T00:00:00Z", "tools")
        val newer = module("Gamma", 1000, "2026-03-01T00:00:00Z", "TOOLS")
        val index = listOf(old, newer, fresh)
        val hidden = HiddenModules(packages = setOf(newer.packageName), keywords = listOf(" ALPHA "))
        val filtered = HomeShelves.build(index, hidden)
        assertEquals(listOf(fresh), filtered.recentlyUpdated)
        assertEquals(listOf(fresh), filtered.search("tools"))
        assertEquals(listOf(fresh, old), HomeShelves.build(index, hidden.copy(keywords = emptyList())).search("TOOLS"))
    }
}

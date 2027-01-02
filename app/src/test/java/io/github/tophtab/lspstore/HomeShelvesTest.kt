package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.device.ScopeLabelResolver
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.ScopeAppCatalog
import io.github.tophtab.lspstore.domain.model.resolveScopeName
import io.github.tophtab.lspstore.ui.screens.home.CatalogSearchResult
import io.github.tophtab.lspstore.ui.screens.home.HomeShelves
import io.github.tophtab.lspstore.ui.screens.home.catalogSearchResults
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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
    fun `search filters both pre-sorted shelves requires all terms and honours hidden rules`() {
        val old = module("Alpha", 100, "2026-01-01T00:00:00Z", "TOOLS")
        val tiedHigh = module("Charlie", 100, "2026-01-15T00:00:00Z", "tools")
        val fresh = module("Beta", 0, "2026-02-01T00:00:00Z", "tools")
        val hidden = module("Hidden", 1000, "2026-03-01T00:00:00Z", "tools")
        val shelves =
            HomeShelves.build(
                listOf(old, tiedHigh, hidden, fresh),
                HiddenModules(packages = setOf(hidden.packageName)),
            )
        val toolsMatch = shelves.search("  Tools  ")
        assertEquals(listOf(fresh, tiedHigh, old), toolsMatch.recentlyUpdated)
        assertEquals(listOf(old, tiedHigh, fresh), toolsMatch.mostStarred)
        assertEquals(listOf(fresh), shelves.search("DEV.BETA").recentlyUpdated)
        assertEquals(listOf(fresh), shelves.search("DEV.BETA").mostStarred)
        assertEquals(listOf(old), shelves.search("alpha").recentlyUpdated)
        assertEquals(HomeShelves(), shelves.search(" "))
        assertEquals(HomeShelves(), shelves.search("hidden"))

        val douyin = module("Douyin Helper", 10, "2026-01-01T00:00:00Z", "抖音 视频工具")
        val wechat = module("WeChat", 5, "2026-01-02T00:00:00Z", "微信")
        val multi = HomeShelves.build(listOf(douyin, wechat), HiddenModules())
        assertEquals(listOf(douyin), multi.search("douyin 抖音").recentlyUpdated)
        assertEquals(listOf(douyin), multi.search("douyin 抖音").mostStarred)
        assertEquals(listOf(douyin), multi.search(" \u3000抖音\tdev.douyin ").recentlyUpdated)
        assertEquals(HomeShelves(), multi.search("抖音 微信"))
    }

    @Test
    fun `search matches build tie-breaking on equal stars and title and handles single multi-term and empty hits`() {
        // Same stars and title, differing packageName and publish time so recentlyUpdated order
        // disagrees with packageName order.
        val newestPkgC = module("Twin", 50, "2026-03-01T00:00:00Z", "net tools", pkg = "dev.twin.c")
        val middlePkgA = module("Twin", 50, "2026-02-01T00:00:00Z", "net tools", pkg = "dev.twin.a")
        val oldestPkgB = module("Twin", 50, "2026-01-01T00:00:00Z", "net tools", pkg = "dev.twin.b")
        val higherStars = module("Apex", 100, "2025-12-01T00:00:00Z", "net tools", pkg = "dev.apex")
        val shelves =
            HomeShelves.build(
                listOf(newestPkgC, oldestPkgB, higherStars, middlePkgA),
                HiddenModules(),
            )
        val expectedStarOrder = listOf(higherStars, middlePkgA, oldestPkgB, newestPkgC)
        assertEquals(expectedStarOrder, shelves.mostStarred)

        // Multi-term hit matching all four modules must match build()'s exact tie-break order.
        val multiHit = shelves.search("net tools")
        assertEquals(listOf(newestPkgC, middlePkgA, oldestPkgB, higherStars), multiHit.recentlyUpdated)
        assertEquals(expectedStarOrder, multiHit.mostStarred)

        // Single-hit search reuses the single match without changing ordering.
        val singleHit = shelves.search("dev.twin.b")
        assertEquals(listOf(oldestPkgB), singleHit.recentlyUpdated)
        assertEquals(listOf(oldestPkgB), singleHit.mostStarred)

        // Multi-term query narrowing to a subset preserves deterministic packageName tie-breaking.
        val twinOnly = shelves.search("twin tools")
        assertEquals(listOf(middlePkgA, oldestPkgB, newestPkgC), twinOnly.mostStarred)

        // No-hit query returns empty shelves.
        assertEquals(HomeShelves(), shelves.search("net missing"))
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
        assertEquals(listOf(fresh), filtered.search("tools").recentlyUpdated)
        assertEquals(listOf(fresh), filtered.search("tools").mostStarred)
        val withoutKeyword = HomeShelves.build(index, hidden.copy(keywords = emptyList())).search("TOOLS")
        assertEquals(listOf(fresh, old), withoutKeyword.recentlyUpdated)
        assertEquals(listOf(old, fresh), withoutKeyword.mostStarred)
    }

    @Test
    fun `catalogSearchResults offloads filtering cancels superseded queries and clears blank immediately`() =
        runTest {
            val dispatcher = QueuedDispatcher()
            val alpha = module("Alpha", 100, "2026-01-01T00:00:00Z", "tools")
            val beta = module("Beta", 200, "2026-02-01T00:00:00Z", "tools")
            val countingRecent = CountingList(listOf(beta, alpha))
            val countingStarred = CountingList(listOf(beta, alpha))
            val shelvesFlow = MutableStateFlow(HomeShelves(countingRecent, countingStarred))
            val queryFlow = MutableStateFlow("")
            val emitted = mutableListOf<CatalogSearchResult>()

            backgroundScope.launch {
                catalogSearchResults(shelvesFlow, queryFlow, dispatcher).collect { emitted += it }
            }
            runCurrent()
            // Blank query emits empty immediately without dispatching background work.
            assertEquals(listOf(CatalogSearchResult("")), emitted)
            assertEquals(0, dispatcher.pendingCount)
            assertEquals(0, countingRecent.reads)

            // Typing rapidly supersedes the first query before the background dispatcher runs.
            queryFlow.value = "tools"
            runCurrent()
            assertEquals(0, countingRecent.reads)
            queryFlow.value = "alpha"
            runCurrent()
            assertEquals(0, countingRecent.reads)

            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(2, emitted.size)
            assertEquals("alpha", emitted.last().query)
            assertEquals(listOf(alpha), emitted.last().shelves.recentlyUpdated)
            assertEquals(listOf(alpha), emitted.last().shelves.mostStarred)
            assertEquals(0, countingStarred.reads)

            // Updating shelves (e.g. hiding alpha) recomputes active search on the background dispatcher.
            shelvesFlow.value = HomeShelves.build(listOf(alpha, beta), HiddenModules(packages = setOf(alpha.packageName)))
            runCurrent()
            assertEquals(2, emitted.size)
            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(3, emitted.size)
            assertEquals(HomeShelves(), emitted.last().shelves)

            // Clearing to blank emits empty immediately without background dispatch.
            val pendingBeforeBlank = dispatcher.pendingCount
            queryFlow.value = "   "
            runCurrent()
            assertEquals(pendingBeforeBlank, dispatcher.pendingCount)
            assertEquals(CatalogSearchResult("   "), emitted.last())
        }

    @Test
    fun `synthetic 5000 module catalog benchmark confirms zero main-thread scanning`() =
        runTest {
            val catalog =
                List(5_000) { i ->
                    module(
                        name = "Module $i",
                        stars = (i * 37) % 10_000,
                        date = "2026-01-${(i % 28 + 1).toString().padStart(2, '0')}T00:00:00Z",
                        summary = if (i % 10 == 0) "networking tools helper" else "utility extension",
                        pkg = "dev.example.mod$i",
                    )
                }
            val built = HomeShelves.build(catalog, HiddenModules())
            val countingRecent = CountingList(built.recentlyUpdated)
            val countingStarred = CountingList(built.mostStarred)
            val countingShelves = HomeShelves(countingRecent, countingStarred)
            val query = "tools helper"

            // Baseline: synchronous main-thread filter + composition-time sort.
            val baselineStartNs = System.nanoTime()
            val baselineRecent = built.recentlyUpdated.filter { it.matchesText(query) }
            val baselineStarred = baselineRecent.sortedByDescending { it.stars }
            val baselineNs = System.nanoTime() - baselineStartNs
            assertEquals(500, baselineRecent.size)
            assertEquals(500, baselineStarred.size)

            // Post-fix: main-thread handler only updates MutableStateFlow; zero catalog reads occur on main.
            val dispatcher = QueuedDispatcher()
            val shelvesFlow = MutableStateFlow(countingShelves)
            val queryFlow = MutableStateFlow("")
            var latest = CatalogSearchResult("")
            backgroundScope.launch {
                catalogSearchResults(shelvesFlow, queryFlow, dispatcher).collect { latest = it }
            }
            runCurrent()

            val postFixMainStartNs = System.nanoTime()
            queryFlow.value = query
            runCurrent()
            val postFixMainNs = System.nanoTime() - postFixMainStartNs

            assertEquals(0, countingRecent.reads)
            assertEquals(0, countingStarred.reads)
            assertTrue("Expected queued background search", dispatcher.pendingCount > 0)

            val searchStartNs = System.nanoTime()
            dispatcher.runAll()
            runCurrent()
            val searchNs = System.nanoTime() - searchStartNs
            assertEquals(0, countingStarred.reads)
            assertEquals(500, latest.shelves.recentlyUpdated.size)
            assertEquals(500, latest.shelves.mostStarred.size)
            assertEquals(
                built.mostStarred.filter { it.matchesText(query) },
                latest.shelves.mostStarred,
            )
            println(
                "CatalogSearchBenchmark (5000 modules): baselineSync=${baselineNs / 1_000}us, " +
                    "postFixMainThread=${postFixMainNs / 1_000}us, singlePassSearch=${searchNs / 1_000}us, " +
                    "mainReads=0, starredReads=${countingStarred.reads}",
            )
        }

    @Test
    fun `host app search matches raw scope installed labels Chinese and English aliases and multi-term queries`() {
        val wxHook =
            uiModule(
                packageName = "dev.hook.recall",
                title = "AntiRecall",
                summary = "防撤回增强工具",
                stars = 500,
                latestTime = "2026-02-01T00:00:00Z",
                scope = listOf("com.tencent.mm"),
            )
        val biliMod =
            uiModule(
                packageName = "dev.hook.stream",
                title = "StreamClean",
                summary = "去广告",
                stars = 300,
                latestTime = "2026-02-02T00:00:00Z",
                scope = listOf("tv.danmaku.bili"),
            )
        val systemUiMod =
            uiModule(
                packageName = "dev.hook.status",
                title = "StatusBarTweak",
                summary = "Clock style",
                stars = 200,
                latestTime = "2026-02-03T00:00:00Z",
            )
        val customAppMod =
            uiModule(
                packageName = "dev.hook.custom",
                title = "CustomHelper",
                summary = "Utility",
                stars = 100,
                latestTime = "2026-02-04T00:00:00Z",
                scope = listOf("com.vendor.unmapped.reader"),
            )
        val shelves = HomeShelves.build(listOf(wxHook, biliMod, systemUiMod, customAppMod), HiddenModules())
        val extraScope = mapOf(systemUiMod.packageName to listOf("com.android.systemui"))
        val installedLabels =
            mapOf(
                "com.vendor.unmapped.reader" to "极简阅读器",
                "com.tencent.mm" to "我的微信",
            )

        // Match uninstalled/mapped host app via Chinese name, English name, full pinyin alias, and raw package.
        assertEquals(listOf(wxHook), shelves.search("微信").recentlyUpdated)
        assertEquals(listOf(wxHook), shelves.search("WeChat").recentlyUpdated)
        assertEquals(listOf(wxHook), shelves.search("weixin").recentlyUpdated)
        assertEquals(listOf(wxHook), shelves.search("com.tencent.mm").recentlyUpdated)
        assertEquals(listOf(wxHook), shelves.search("微信 防撤回").recentlyUpdated)

        // Match Bilibili via common Chinese nickname and English name.
        assertEquals(listOf(biliMod), shelves.search("B站").recentlyUpdated)
        assertEquals(listOf(biliMod), shelves.search("bilibili").recentlyUpdated)
        assertEquals(listOf(biliMod), shelves.search("哔哩哔哩 去广告").recentlyUpdated)

        // Match scope supplied via extraScope map (e.g. from background scope_index.json).
        assertEquals(listOf(systemUiMod), shelves.search("系统界面", scopeIndex = extraScope).recentlyUpdated)
        assertEquals(listOf(systemUiMod), shelves.search("System UI", scopeIndex = extraScope).recentlyUpdated)

        // Match unmapped package via installed device label (Tier 1).
        assertEquals(listOf(customAppMod), shelves.search("极简阅读器", installedLabels = installedLabels).recentlyUpdated)
        assertEquals(listOf(wxHook), shelves.search("我的微信", installedLabels = installedLabels).recentlyUpdated)
    }

    @Test
    fun `short pinyin-initial and two-letter abbreviations no longer match scope aliases`() {
        val wechatMod =
            uiModule(
                packageName = "dev.hook.recall",
                title = "AntiRecall",
                summary = "防撤回增强工具",
                scope = listOf("com.tencent.mm"),
            )
        val alipayMod =
            uiModule(
                packageName = "dev.hook.pay",
                title = "PayTweak",
                summary = "支付界面净化",
                scope = listOf("com.eg.android.AlipayGphone"),
            )
        val telegramMod =
            uiModule(
                packageName = "dev.hook.chat",
                title = "ChatEnhance",
                summary = "聊天增强",
                scope = listOf("org.telegram.messenger"),
            )
        val shelves = HomeShelves.build(listOf(wechatMod, alipayMod, telegramMod), HiddenModules())

        // Removed short abbreviations must not match scope aliases.
        assertTrue(shelves.search("wx").recentlyUpdated.isEmpty())
        assertTrue(shelves.search("zfb").recentlyUpdated.isEmpty())
        assertTrue(shelves.search("tg").recentlyUpdated.isEmpty())

        assertFalse(ScopeAppCatalog.matchesTerm("com.tencent.mm", "wx"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.eg.android.AlipayGphone", "zfb"))
        assertFalse(ScopeAppCatalog.matchesTerm("org.telegram.messenger", "tg"))
        assertFalse(ScopeAppCatalog.matchesTerm("org.thunderdog.challegram", "tg"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.google.android.youtube", "yt"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.xunmeng.pinduoduo", "pdd"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.xingin.xhs", "xhs"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.facebook.katana", "fb"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.discord", "dc"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.whatsapp", "wa"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.ghisler.android.TotalCommander", "TC"))
        assertFalse(ScopeAppCatalog.matchesTerm("com.coolapk.market", "绿帽"))

        // Official Chinese/English names and common Chinese nicknames still match.
        assertEquals(listOf(alipayMod), shelves.search("支付宝").recentlyUpdated)
        assertEquals(listOf(alipayMod), shelves.search("Alipay").recentlyUpdated)
        assertEquals(listOf(telegramMod), shelves.search("电报").recentlyUpdated)
        assertEquals(listOf(telegramMod), shelves.search("Telegram").recentlyUpdated)
        assertEquals(listOf(wechatMod), shelves.search("微信").recentlyUpdated)
        assertEquals(listOf(wechatMod), shelves.search("WeChat").recentlyUpdated)
        assertTrue(ScopeAppCatalog.matchesTerm("com.tencent.mobileqq", "QQ"))
        assertTrue(ScopeAppCatalog.matchesTerm("com.jingdong.app.mall", "JD"))
        assertTrue(ScopeAppCatalog.matchesTerm("com.google.android.youtube", "油管"))
        assertTrue(ScopeAppCatalog.matchesTerm("com.coolapk.market", "小绿书"))
        assertTrue(ScopeAppCatalog.matchesTerm("com.coolapk.market", "酷市场"))
        assertTrue(ScopeAppCatalog.matchesTerm("com.coolapk.market", "coolapk"))
    }

    @Test
    fun `scope name resolution prioritizes installed label over static fallback and sorts installed first`() =
        runTest {
            // Tier 1 (installed label) takes precedence over Tier 2 (static catalog).
            assertEquals("My WeChat", resolveScopeName("com.tencent.mm", installedLabel = "My WeChat", isChineseLocale = true))
            // If installed label equals raw package name, fall through to Tier 2 friendly name.
            assertEquals("微信", resolveScopeName("com.tencent.mm", installedLabel = "com.tencent.mm", isChineseLocale = true))
            assertEquals("WeChat", resolveScopeName("com.tencent.mm", installedLabel = null, isChineseLocale = false))

            // System targets and OEM targets resolve cleanly in both Chinese and English locales.
            assertEquals("系统框架", resolveScopeName("android", installedLabel = null, isChineseLocale = true))
            assertEquals("Android System", resolveScopeName("system", installedLabel = null, isChineseLocale = false))
            assertEquals("系统界面", resolveScopeName("com.android.systemui", installedLabel = null, isChineseLocale = true))
            assertEquals("System UI", resolveScopeName("com.android.systemui", installedLabel = null, isChineseLocale = false))
            assertEquals("小米桌面", resolveScopeName("com.miui.home", installedLabel = null, isChineseLocale = true))
            assertEquals("com.unknown.example", resolveScopeName("com.unknown.example", installedLabel = null, isChineseLocale = true))

            // ScopeLabelResolver caches installed labels, invalidates per-package, and sorts installed targets first.
            var lookups = 0
            var localeTag = "zh-CN"
            val installedMap =
                mutableMapOf(
                    "com.tencent.mm" to "微信(本地)",
                    "com.custom.app" to "Custom Local App",
                )
            val resolver =
                ScopeLabelResolver(
                    localeTagProvider = { localeTag },
                    isChineseProvider = { localeTag.startsWith("zh") },
                    loadInstalledLabel = { pkg ->
                        lookups++
                        val label = installedMap[pkg]
                        if (label != null) {
                            ScopeLabelResolver.InstalledLabelResult.Installed(label)
                        } else {
                            ScopeLabelResolver.InstalledLabelResult.NotInstalled
                        }
                    },
                )

            val resolved =
                resolver.resolveDetailScope(
                    listOf("tv.danmaku.bili", "com.tencent.mm", "com.unknown.pkg", "system", "com.custom.app"),
                )
            assertEquals(
                listOf("com.tencent.mm", "system", "com.custom.app", "tv.danmaku.bili", "com.unknown.pkg"),
                resolved.map { it.packageName },
            )
            assertEquals(
                listOf("微信(本地)", "系统框架", "Custom Local App", "哔哩哔哩", "com.unknown.pkg"),
                resolved.map { it.label },
            )
            assertEquals(listOf(true, true, true, false, false), resolved.map { it.installed })
            assertEquals(listOf(true, true, true, true, false), resolved.map { it.hasFriendlyName })

            // Second call uses in-memory cache (zero extra lookups).
            val lookupsAfterFirst = lookups
            resolver.resolveInstalledLabels(listOf("com.tencent.mm", "com.custom.app", "tv.danmaku.bili"))
            assertEquals(lookupsAfterFirst, lookups)

            // Locale change invalidates cache and switches static fallback to English.
            localeTag = "en-US"
            val enResolved = resolver.resolveDetailScope(listOf("tv.danmaku.bili", "system"))
            assertEquals(listOf("Android System", "Bilibili"), enResolved.map { it.label })
        }
}

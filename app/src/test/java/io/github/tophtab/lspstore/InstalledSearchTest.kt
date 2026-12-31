package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.ui.screens.installed.LINK_PICKER_LIMIT
import io.github.tophtab.lspstore.ui.screens.installed.LinkPickerSearchResult
import io.github.tophtab.lspstore.ui.screens.installed.linkPickerResults
import io.github.tophtab.lspstore.ui.screens.installed.linkPickerSearchResults
import io.github.tophtab.lspstore.ui.screens.installed.matching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class InstalledSearchTest {
    private fun installed(
        label: String,
        packageName: String = "dev.$label",
        description: String? = null,
    ) = uiInstalled(
        packageName = packageName,
        label = label,
        code = 1,
        name = "1.0",
        description = description,
    )

    private fun repo(
        title: String,
        packageName: String = "dev.$title",
        summary: String? = null,
    ) = uiModule(
        packageName = packageName,
        title = title,
        summary = summary,
        latest = null,
    )

    @Test
    fun `blank query keeps installed rows`() {
        val rows = listOf(installed("Douyin"), installed("WeChat"))
        assertEquals(rows, rows.matching(""))
        assertEquals(rows, rows.matching("   "))
    }

    @Test
    fun `installed search requires every term within one row`() {
        val douyin = installed("抖音", description = "微信 登录工具")
        val wechat = installed("微信")
        val rows = listOf(douyin, wechat)

        assertEquals(listOf(douyin), rows.matching("抖音 微信"))
        assertEquals(listOf(douyin), rows.matching(" \u3000抖音\tdev.抖音 "))
        assertEquals(rows, rows.matching("微信"))
        assertTrue(rows.matching("抖音 不存在的词").isEmpty())
    }

    @Test
    fun `installed rows also match their repository entry`() {
        val better = installed("BetterHeybox", packageName = "com.better.heybox")
        val repository =
            mapOf(
                "com.better.heybox" to
                    repo(
                        "BetterHeybox——小黑盒增强",
                        packageName = "com.better.heybox",
                        summary = "为小黑盒 App 添加更多功能项",
                    ),
            )

        assertEquals(listOf(better), listOf(better).matching("小黑盒", repository))
        assertEquals(listOf(better), listOf(better).matching("小黑盒 增强", repository))
        assertTrue(listOf(better).matching("小黑盒", emptyMap()).isEmpty())
    }

    @Test
    fun `installed search combines installed and repository fields`() {
        val row = installed("BetterHeybox", packageName = "com.better.heybox", description = "English only")
        val repository =
            mapOf(
                "com.better.heybox" to
                    repo(
                        "BetterHeybox——小黑盒增强",
                        packageName = "com.better.heybox",
                        summary = "为小黑盒 App 添加更多功能项",
                    ),
            )

        assertEquals(listOf(row), listOf(row).matching("english 小黑盒", repository))
        assertEquals(listOf(row), listOf(row).matching(" \u3000小黑盒\tenglish ", repository))
        assertTrue(listOf(row).matching("english 不存在的词", repository).isEmpty())
    }

    @Test
    fun `update rows follow the installed row rule`() {
        val douyin =
            UpdateInfo(
                module = repo("Douyin Helper"),
                installed = installed("抖音"),
                latest = ModuleVersion(1, "1", "1-1"),
            )
        val wechat =
            UpdateInfo(
                module = repo("WeChat"),
                installed = installed("微信"),
                latest = ModuleVersion(1, "1", "1-1"),
            )
        val rows = listOf(douyin, wechat)

        assertEquals(rows, rows.matching("", completed = emptySet()))
        assertEquals(listOf(douyin), rows.matching("douyin 抖音", completed = emptySet()))
        assertEquals(listOf(wechat), rows.matching("微信", completed = emptySet()))
        assertTrue(rows.matching("douyin 微信", completed = emptySet()).isEmpty())
        assertEquals(
            listOf(wechat),
            rows.matching("", completed = setOf(douyin.module.packageName)),
        )
    }

    @Test
    fun `linkPickerResults matches title and package and enforces LINK_PICKER_LIMIT`() {
        val catalog = List(80) { i -> repo("Helper $i", packageName = "dev.example.mod$i") }
        assertEquals(LINK_PICKER_LIMIT, linkPickerResults("", catalog).size)
        assertEquals(LINK_PICKER_LIMIT, linkPickerResults("   ", catalog).size)
        assertEquals(LINK_PICKER_LIMIT, linkPickerResults("helper", catalog).size)
        assertEquals(listOf(catalog[79]), linkPickerResults("DEV.EXAMPLE.MOD79", catalog))
        assertTrue(linkPickerResults("nonexistent", catalog).isEmpty())
    }

    @Test
    fun `linkPickerSearchResults offloads filtering cancels superseded queries and reacts to index updates`() =
        runTest {
            val dispatcher = QueuedDispatcher()
            val alpha = repo("Alpha Tool", packageName = "dev.alpha")
            val beta = repo("Beta Tool", packageName = "dev.beta")
            val countingCatalog = CountingList(listOf(alpha, beta))
            val modulesFlow = MutableStateFlow<List<Module>>(countingCatalog)
            val queryFlow = MutableStateFlow<String?>(null)
            val emitted = mutableListOf<LinkPickerSearchResult>()

            backgroundScope.launch {
                linkPickerSearchResults(modulesFlow, queryFlow, dispatcher).collect { emitted += it }
            }
            runCurrent()
            assertTrue(emitted.isEmpty())
            assertEquals(0, countingCatalog.reads)

            // Rapidly typing supersedes earlier queries before background execution.
            queryFlow.value = "tool"
            runCurrent()
            assertEquals(0, countingCatalog.reads)
            queryFlow.value = "beta"
            runCurrent()
            assertEquals(0, countingCatalog.reads)

            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(1, emitted.size)
            assertEquals("beta", emitted.single().query)
            assertEquals(listOf(beta), emitted.single().results)

            // Index refresh recomputes results off the main thread while picker is open.
            val gamma = repo("Beta Extra", packageName = "dev.beta.extra")
            modulesFlow.value = listOf(alpha, beta, gamma)
            runCurrent()
            assertEquals(1, emitted.size)
            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(2, emitted.size)
            assertEquals(listOf(beta, gamma), emitted.last().results)

            // Closing the picker cancels in-flight work and emits nothing.
            queryFlow.value = "alpha"
            runCurrent()
            queryFlow.value = null
            runCurrent()
            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(2, emitted.size)
        }

    private class CountingList<T>(
        private val entries: List<T>,
    ) : AbstractList<T>() {
        var reads = 0
        override val size get() = entries.size

        override fun get(index: Int): T {
            reads++
            return entries[index]
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            queued += block
        }

        fun runAll() {
            while (queued.isNotEmpty()) queued.removeFirst().run()
        }
    }
}

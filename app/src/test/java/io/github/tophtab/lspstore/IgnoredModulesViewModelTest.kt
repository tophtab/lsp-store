package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.ui.screens.library.IgnoredKeywordItem
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModuleItem
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModulesViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IgnoredModulesViewModelTest {
    @Test
    fun restorePackagePerformsZeroCatalogScans() =
        runTestWithMain {
            val catalog = CountingList(sampleModules())
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = setOf("com.ss.aweme", "com.tencent.mm"),
                            keywords = listOf("douyin", "wechat"),
                        ),
                    loadIndex = { catalog },
                )
            harness.drain()

            assertEquals(
                listOf(
                    IgnoredModuleItem("com.ss.aweme", "Douyin Helper"),
                    IgnoredModuleItem("com.tencent.mm", "WeChat Tweaks"),
                ),
                harness.viewModel.state.value.items,
            )
            assertEquals(
                listOf(
                    IgnoredKeywordItem("douyin", 1),
                    IgnoredKeywordItem("wechat", 1),
                ),
                harness.viewModel.state.value.keywords,
            )

            val readsBeforeRestore = catalog.reads
            harness.viewModel.restore("com.ss.aweme")
            harness.drain()

            assertEquals(
                listOf(IgnoredModuleItem("com.tencent.mm", "WeChat Tweaks")),
                harness.viewModel.state.value.items,
            )
            assertEquals(
                listOf(
                    IgnoredKeywordItem("douyin", 1),
                    IgnoredKeywordItem("wechat", 1),
                ),
                harness.viewModel.state.value.keywords,
            )
            assertEquals(0, catalog.reads - readsBeforeRestore)
        }

    @Test
    fun removeKeywordPerformsZeroScansAndPrunesCacheEntry() =
        runTestWithMain {
            val catalog = CountingList(sampleModules())
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = emptySet(),
                            keywords = listOf("douyin", "wechat"),
                        ),
                    loadIndex = { catalog },
                )
            harness.drain()

            val readsBeforeRemove = catalog.reads
            harness.viewModel.removeKeyword("douyin")
            harness.drain()

            assertEquals(
                listOf(IgnoredKeywordItem("wechat", 1)),
                harness.viewModel.state.value.keywords,
            )
            assertEquals(0, catalog.reads - readsBeforeRemove)

            // Re-adding the removed keyword without running preview must scan once,
            // proving its cache entry was pruned on removal.
            val readsBeforeReadd = catalog.reads
            harness.viewModel.openAddKeyword()
            harness.viewModel.onKeywordDraftChange("douyin")
            harness.viewModel.addKeyword()
            harness.drain()

            assertEquals(
                listOf(
                    IgnoredKeywordItem("douyin", 1),
                    IgnoredKeywordItem("wechat", 1),
                ),
                harness.viewModel.state.value.keywords,
            )
            assertEquals(catalog.size, catalog.reads - readsBeforeReadd)
        }

    @Test
    fun addKeywordReusesCompletedDraftPreviewWithZeroRebuildScans() =
        runTestWithMain {
            val catalog = CountingList(sampleModules())
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = emptySet(),
                            keywords = listOf("douyin"),
                        ),
                    loadIndex = { catalog },
                )
            harness.drain()

            // Preview scans once for the new draft.
            val readsBeforePreview = catalog.reads
            harness.viewModel.openAddKeyword()
            harness.viewModel.onKeywordDraftChange("  wechat  ")
            harness.drain()
            assertEquals(1, harness.viewModel.state.value.keywordMatchCount)
            assertEquals(catalog.size, catalog.reads - readsBeforePreview)

            // Submitting the keyword reuses the preview count with 0 additional scans.
            val readsBeforeAdd = catalog.reads
            harness.viewModel.addKeyword()
            harness.drain()

            assertFalse(harness.viewModel.state.value.isAddingKeyword)
            assertEquals("", harness.viewModel.state.value.keywordDraft)
            assertNull(harness.viewModel.state.value.keywordMatchCount)
            assertEquals(
                listOf(
                    IgnoredKeywordItem("wechat", 1),
                    IgnoredKeywordItem("douyin", 1),
                ),
                harness.viewModel.state.value.keywords,
            )
            assertEquals(0, catalog.reads - readsBeforeAdd)
        }

    @Test
    fun addKeywordBeforePreviewCompletesScansOnlySingleNewKeyword() =
        runTestWithMain {
            val catalog = CountingList(sampleModules())
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = emptySet(),
                            keywords = listOf("douyin", "music"),
                        ),
                    loadIndex = { catalog },
                )
            harness.drain()

            val readsBeforeAdd = catalog.reads
            harness.viewModel.openAddKeyword()
            harness.viewModel.onKeywordDraftChange("wechat")
            // Confirm immediately before computeDispatcher executes the preview job.
            harness.viewModel.addKeyword()
            harness.drain()

            assertEquals(
                listOf(
                    IgnoredKeywordItem("wechat", 1),
                    IgnoredKeywordItem("douyin", 1),
                    IgnoredKeywordItem("music", 1),
                ),
                harness.viewModel.state.value.keywords,
            )
            // Existing keywords ("douyin", "music") hit cache; only "wechat" is scanned once.
            assertEquals(catalog.size, catalog.reads - readsBeforeAdd)
        }

    @Test
    fun refreshPreservesCacheOnSameReferenceAndInvalidatesOnNewCatalogReference() =
        runTestWithMain {
            val catalogV1 = CountingList(sampleModules())
            val catalogV2 =
                CountingList(
                    sampleModules() +
                        uiModule(
                            packageName = "com.ss.aweme.lite",
                            title = "Douyin Lite",
                            summary = "抖音 极速版",
                        ),
                )
            var currentCatalog: CountingList<Module> = catalogV1
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = emptySet(),
                            keywords = listOf("douyin", "wechat"),
                        ),
                    loadIndex = { currentCatalog },
                )
            harness.drain()
            assertEquals(
                listOf(
                    IgnoredKeywordItem("douyin", 1),
                    IgnoredKeywordItem("wechat", 1),
                ),
                harness.viewModel.state.value.keywords,
            )

            // Same catalog list reference: load() builds byPackage (1x catalog.size),
            // but keyword counts are served from cache (0 keyword scans).
            val readsBeforeSameRefresh = catalogV1.reads
            harness.viewModel.refresh()
            harness.drain()
            assertEquals(catalogV1.size, catalogV1.reads - readsBeforeSameRefresh)

            // New catalog list reference invalidates cache and recomputes all keyword counts.
            currentCatalog = catalogV2
            harness.viewModel.refresh()
            harness.drain()

            assertEquals(
                listOf(
                    IgnoredKeywordItem("douyin", 2),
                    IgnoredKeywordItem("wechat", 1),
                ),
                harness.viewModel.state.value.keywords,
            )
            // 1 pass for associateBy + 2 passes for the 2 keywords on the new catalog.
            assertEquals(catalogV2.size * 3, catalogV2.reads)
        }

    @Test
    fun nullCatalogLeavesCountsNullWithoutCachingPlaceholders() =
        runTestWithMain {
            val indexDeferred = CompletableDeferred<List<Module>>()
            val catalog = CountingList(sampleModules())
            val harness =
                Harness(
                    scope = this,
                    initialHidden =
                        HiddenModules(
                            packages = emptySet(),
                            keywords = listOf("douyin"),
                        ),
                    loadIndex = { indexDeferred.await() },
                )
            harness.drain()

            assertEquals(
                listOf(IgnoredKeywordItem("douyin", null)),
                harness.viewModel.state.value.keywords,
            )
            assertEquals(0, catalog.reads)

            // Completing the catalog load must compute real counts rather than returning cached placeholders.
            indexDeferred.complete(catalog)
            harness.drain()

            assertEquals(
                listOf(IgnoredKeywordItem("douyin", 1)),
                harness.viewModel.state.value.keywords,
            )
            // 1 pass for associateBy + 1 pass for "douyin".
            assertEquals(catalog.size * 2, catalog.reads)
        }

    private fun runTestWithMain(block: suspend TestScope.() -> Unit) {
        val mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            runTest(mainDispatcher) {
                block()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun sampleModules(): List<Module> =
        listOf(
            uiModule("com.ss.aweme", title = "Douyin Helper", summary = "抖音 视频工具"),
            uiModule("com.tencent.mm", title = "WeChat Tweaks", summary = "微信 助手"),
            uiModule("com.netease.cloudmusic", title = "Music Plus", summary = "音乐 增强"),
        )

    private class Harness(
        private val scope: TestScope,
        initialHidden: HiddenModules,
        loadIndex: suspend () -> List<Module>,
    ) {
        val computeDispatcher = QueuedDispatcher()
        val libraryRepository = FakeLibraryRepository(initialHidden)
        val moduleRepository = FakeModuleRepository(loadIndex)
        val viewModel =
            IgnoredModulesViewModel(
                moduleRepository = moduleRepository,
                libraryRepository = libraryRepository,
                validateDraft = { draft, currentKeywords ->
                    when {
                        draft.isEmpty() -> "blank"
                        draft.length > HiddenModules.MAX_KEYWORD_LENGTH -> "too_long"
                        currentKeywords.any { it.equals(draft, ignoreCase = true) } -> "duplicate"
                        currentKeywords.size >= HiddenModules.MAX_KEYWORDS -> "limit"
                        else -> null
                    }
                },
                formatLoadError = { it.message.orEmpty() },
                computeDispatcher = computeDispatcher,
            )

        fun drain() {
            repeat(6) {
                scope.runCurrent()
                computeDispatcher.runAll()
            }
            scope.runCurrent()
        }
    }

    private class FakeModuleRepository(
        private val loadIndex: suspend () -> List<Module>,
    ) : ModuleRepository {
        override suspend fun getCachedIndex(): List<Module>? = null

        override suspend fun getIndex(force: Boolean): List<Module> = loadIndex()

        override suspend fun refreshIndexIfNeeded(
            force: Boolean,
            onPartial: (suspend (List<Module>) -> Unit)?,
        ): List<Module> = loadIndex()

        override fun hasFetchedIndexThisSession(): Boolean = true

        override suspend fun getDetail(packageName: String): ModuleDetail = error("unused")

        override suspend fun clearCache() = Unit

        override fun cacheSizeBytes(): Long = 0L
    }

    private class FakeLibraryRepository(
        initialHidden: HiddenModules,
    ) : LibraryRepository {
        private val hiddenFlow = MutableStateFlow(initialHidden)

        override val favourites: Flow<List<String>> = emptyFlow()
        override val skippedUpdates: Flow<Map<String, SkippedVersion>> = emptyFlow()
        override val ignoredUpdates: Flow<Set<String>> = emptyFlow()
        override val hiddenModules: Flow<HiddenModules> = hiddenFlow
        override val preReleaseModules: Flow<Set<String>> = emptyFlow()
        override val links: Flow<Map<String, String>> = emptyFlow()
        override val variantStates: Flow<Map<String, ModuleVariantState>> = emptyFlow()

        override suspend fun toggleFavourite(packageName: String) = Unit

        override suspend fun skipUpdate(
            packageName: String,
            version: ModuleVersion,
        ) = Unit

        override suspend fun unskipUpdate(packageName: String) = Unit

        override suspend fun clearSkippedUpdates() = Unit

        override suspend fun setUpdateCheckEnabled(
            packageName: String,
            enabled: Boolean,
        ) = Unit

        override suspend fun setModuleIgnored(
            packageName: String,
            ignored: Boolean,
        ) {
            hiddenFlow.value =
                hiddenFlow.value.copy(
                    packages =
                        if (ignored) {
                            hiddenFlow.value.packages + packageName
                        } else {
                            hiddenFlow.value.packages - packageName
                        },
                )
        }

        override suspend fun addIgnoredKeyword(keyword: String) {
            val trimmed = keyword.trim()
            if (trimmed.isEmpty()) return
            val current = hiddenFlow.value.keywords
            if (current.any { it.equals(trimmed, ignoreCase = true) }) return
            hiddenFlow.value = hiddenFlow.value.copy(keywords = listOf(trimmed) + current)
        }

        override suspend fun removeIgnoredKeyword(keyword: String) {
            hiddenFlow.value =
                hiddenFlow.value.copy(
                    keywords = hiddenFlow.value.keywords.filterNot { it.equals(keyword, ignoreCase = true) },
                )
        }

        override suspend fun setPreReleasesEnabled(
            packageName: String,
            enabled: Boolean,
        ) = Unit

        override suspend fun clearIgnoredUpdates() = Unit

        override suspend fun linkModule(
            installedPackage: String,
            repoPackage: String,
        ) = Unit

        override suspend fun unlinkModule(installedPackage: String) = Unit

        override suspend fun clearVariantState(packageName: String) = Unit

        override suspend fun setExplicitPreference(
            packageName: String,
            signature: VariantSignature,
        ) = Unit

        override suspend fun seedVariantStates(entries: Map<String, ModuleVariantState>) = Unit

        override suspend fun recordInstallResult(
            packageName: String,
            ok: Boolean,
            signature: VariantSignature?,
        ) = Unit

        override suspend fun recordConfirmedInstall(
            packageName: String,
            record: ConfirmedInstallRecord,
        ) = Unit

        override suspend fun invalidateConfirmedInstall(
            packageName: String,
            expected: ConfirmedInstallRecord,
        ) = Unit

        override suspend fun migratePreferredVariants() = Unit

        override suspend fun dropNotApplicableVerdicts() = Unit

        override suspend fun snapshot(): LibraryBackup = error("unused")

        override suspend fun restore(
            backup: LibraryBackup,
            mode: LibraryRestoreMode,
        ) = Unit

        override suspend fun restoreIfUnchanged(
            backup: LibraryBackup,
            expectedHash: String,
        ): Boolean = false
    }
}

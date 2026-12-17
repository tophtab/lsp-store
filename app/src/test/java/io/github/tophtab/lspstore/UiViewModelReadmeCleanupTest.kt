package io.github.tophtab.lspstore

import androidx.compose.ui.text.AnnotatedString
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.repository.ExploreRepository
import io.github.tophtab.lspstore.data.repository.ExploreState
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ExploreSnapshot
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.ModuleInstallPreparer
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.usecase.ResolveVariantUseCase
import io.github.tophtab.lspstore.domain.usecase.batchCompletion
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.ui.screens.author.AuthorViewModel
import io.github.tophtab.lspstore.ui.screens.detail.DetailTranslationController
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeBlock
import io.github.tophtab.lspstore.ui.screens.detail.decodeHtmlEntities
import io.github.tophtab.lspstore.ui.screens.detail.parseReadme
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeLink
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeUrl
import io.github.tophtab.lspstore.ui.screens.detail.scanReadmeStructure
import io.github.tophtab.lspstore.ui.screens.explore.ExploreViewModel
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUiState
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUpdateController
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUpdateText
import io.github.tophtab.lspstore.ui.screens.settings.ImmediateSettingsWriter
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiViewModelReadmeCleanupTest {

    // --- DetailTranslationController ---

    @Test
    fun detailTranslationBumpsRequestOnReloadWhileManualTranslationActive() = runTest {
        val state = MutableStateFlow(
            ModuleDetailUiState(
                isLoading = false,
                detail = uiDetail(uiModule(summary = "hello world")),
            ),
        )
        val controller = DetailTranslationController(
            scope = this,
            readState = { state.value },
            updateState = { state.update(it) },
            translate = { Result.success("translated:$it") },
            translateHtml = { Result.success("translated:$it") },
            settings = MutableStateFlow(TranslationSettings()),
            targetLanguage = { "zh" },
            failureMessage = { "failed" },
        )

        controller.toggleTranslation()
        runCurrent()
        assertTrue(state.value.showTranslation)
        val requestAfterManual = state.value.translateRequest
        assertEquals(1, requestAfterManual)

        // Simulate pull-to-refresh clearing cached translations and loading updated detail.
        controller.cancel()
        state.update {
            it.copy(
                translatedSummary = null,
                translatedReadmeHtml = null,
                translatedNotes = emptyMap(),
                detail = uiDetail(uiModule(summary = "updated summary")),
            )
        }
        controller.onDetailLoaded()
        runCurrent()

        assertTrue(state.value.showTranslation)
        assertEquals(requestAfterManual + 1, state.value.translateRequest)
        assertEquals("translated:updated summary", state.value.translatedSummary)
    }

    @Test
    fun detailTranslationSuppressesFailureWhenAlreadyClosed() = runTest {
        val deferred = CompletableDeferred<Result<String>>()
        val state = MutableStateFlow(
            ModuleDetailUiState(
                isLoading = false,
                detail = uiDetail(uiModule(summary = "summary")),
            ),
        )
        var failureCalls = 0
        val controller = DetailTranslationController(
            scope = this,
            readState = { state.value },
            updateState = { state.update(it) },
            translate = { deferred.await() },
            translateHtml = { Result.success(it) },
            settings = MutableStateFlow(TranslationSettings()),
            targetLanguage = { "zh" },
            failureMessage = { failureCalls++; "failed" },
        )

        controller.toggleTranslation()
        runCurrent()
        assertTrue(state.value.showTranslation)
        // Close translation before the in-flight request settles.
        state.update { it.copy(showTranslation = false) }
        deferred.complete(Result.failure(IOException("network down")))
        runCurrent()

        assertFalse(state.value.showTranslation)
        assertNull(state.value.message)
        assertEquals(0, failureCalls)
    }

    // --- InstalledUpdateController ---

    @Test
    fun installedUpdateControllerResetsBatchRunningWhenBatchThrows() = runTest {
        val state = MutableStateFlow(
            InstalledUiState(isLoading = false, updates = listOf(uiUpdate("mod.a"), uiUpdate("mod.b"))),
        )
        val registry = InstallTaskRegistry()
        val resolver = ResolveVariantUseCase(ApkProbe { null })
        val device = DeviceProfile(36, listOf("arm64-v8a"))
        val batch = BatchInstallUseCase(
            prepareInstall = object : ModuleInstallPreparer {
                override suspend fun prepare(
                    info: UpdateInfo,
                    includePreReleases: Boolean,
                    state: ModuleVariantState,
                    onAssetResolved: (ReleaseAsset) -> Unit,
                    onProgress: (Long, Long) -> Unit,
                ): PreparedInstall {
                    throw IllegalStateException("unexpected preparer boom")
                }
            },
            installPrepared = object : ModuleInstaller {
                override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome =
                    InstallOutcome.Completed
            },
            abandonDownload = {},
            downloadSlots = DownloadSlots { 2 },
            registry = registry,
        )
        val controller = InstalledUpdateController(
            scope = this,
            readState = { state.value },
            updateState = { state.update(it) },
            batchInstall = batch,
            registry = registry,
            getDetail = { uiDetail(uiModule(it)) },
            resolveVariant = { release, variant, installed ->
                resolver.resolve(release, variant, device, installed.packageName, installed = InstalledVariantHint.of(installed))
            },
            recordFailure = {},
            startInstall = {},
            cancelInstall = registry::cancel,
            reloadInstalled = {},
            selfPackage = "store",
            text = InstalledUpdateText(
                { "stale" },
                { "check failed" },
                { "variant failed" },
                { result, items -> batchCompletion(result, items).name },
                { "cancelled" },
            ),
        )

        var caught: Throwable? = null
        try {
            controller.updateAll()
            advanceUntilIdle()
        } catch (t: IllegalStateException) {
            caught = t
        }
        assertTrue(caught is IllegalStateException || !state.value.batchRunning)
        assertFalse(state.value.batchRunning)
        assertEquals(0, state.value.batchTotal)
        assertTrue(state.value.rowStates.isEmpty())
    }

    // --- ExploreViewModel ---

    @Test
    fun exploreRefreshWaitsForInstalledScanBeforeRebuildingSnapshot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val scanDeferred = CompletableDeferred<List<InstalledModule>>()
            val modulesRepo = FakeModuleRepository(
                modules = listOf(uiModule("mod.a"), uiModule("mod.b")),
            )
            val installedRepo = FakeInstalledRepository(
                initial = emptyList(),
            )
            val exploreRepo = FakeExploreRepository()
            val vm = ExploreViewModel(
                moduleRepository = modulesRepo,
                installedRepository = installedRepo,
                libraryRepository = FakeLibraryRepository(),
                settingsRepository = FakeSettingsRepository(),
                exploreRepository = exploreRepo,
                packageChanges = MutableSharedFlow<String>(),
                loadFailedMessage = { "failed" },
                resetDoneMessage = { "reset" },
            )
            advanceUntilIdle()
            assertEquals(setOf("mod.a", "mod.b"), vm.state.value.recentlyUpdated.map { it.packageName }.toSet())

            // On refresh, the catalog returns immediately while the installed scan is slower
            // and discovers mod.a was just installed.
            installedRepo.nextScan = { scanDeferred.await() }
            vm.refresh()
            runCurrent()
            // Wait for catalog refresh to reach scanJob.join(), then complete scan with mod.a installed.
            scanDeferred.complete(listOf(uiInstalled("mod.a")))
            advanceUntilIdle()

            assertEquals(listOf("mod.b"), vm.state.value.recentlyUpdated.map { it.packageName })
            assertEquals(listOf("mod.b"), exploreRepo.lastSavedPackages)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun exploreClearSeenRebuildsSnapshotOnlyOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val modulesRepo = FakeModuleRepository(modules = listOf(uiModule("mod.a"), uiModule("mod.b")))
            val exploreRepo = FakeExploreRepository(
                initialSeenAt = mapOf("mod.a" to System.currentTimeMillis()),
                initialSnapshot = ExploreSnapshot(packages = listOf("mod.b")),
            )
            val vm = ExploreViewModel(
                moduleRepository = modulesRepo,
                installedRepository = FakeInstalledRepository(emptyList()),
                libraryRepository = FakeLibraryRepository(),
                settingsRepository = FakeSettingsRepository(),
                exploreRepository = exploreRepo,
                packageChanges = MutableSharedFlow<String>(),
                loadFailedMessage = { "failed" },
                resetDoneMessage = { "reset" },
            )
            advanceUntilIdle()
            val savesBefore = exploreRepo.saveSnapshotCalls

            // External clearSeen (e.g. from Settings) clears both seenAt and snapshot atomically.
            exploreRepo.clearSeen()
            advanceUntilIdle()

            assertEquals(savesBefore + 1, exploreRepo.saveSnapshotCalls)
            assertEquals(setOf("mod.a", "mod.b"), vm.state.value.recentlyUpdated.map { it.packageName }.toSet())
        } finally {
            Dispatchers.resetMain()
        }
    }

    // --- AuthorViewModel ---

    @Test
    fun authorViewModelRecognizesLinkedInstalledModules() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val authored = uiModule("repo.pkg").copy(contributor = "alice")
            val libraryRepo = FakeLibraryRepository(
                initialLinks = mapOf("installed.alias" to "repo.pkg"),
            )
            val vm = AuthorViewModel(
                moduleRepository = FakeModuleRepository(listOf(authored)),
                installedRepository = FakeInstalledRepository(listOf(uiInstalled("installed.alias"))),
                libraryRepository = libraryRepo,
                author = "alice",
                errorMessage = { "failed" },
            )
            advanceUntilIdle()

            assertEquals(listOf("repo.pkg"), vm.state.value.modules.map { it.packageName })
            assertEquals(setOf("repo.pkg"), vm.state.value.installedPackages)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // --- ImmediateSettingsWriter shared lockKey ---

    @Test
    fun immediateSettingsWriterSerializesDifferentFlowsSharingLockKey() = runTest {
        val writer = ImmediateSettingsWriter(this)
        val first = MutableStateFlow(false)
        val second = MutableStateFlow(0)
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val sharedKey = Any()

        writer.save(first, true, lockKey = sharedKey) {
            events += "first-start"
            gate.await()
            first.value = it
            events += "first-end"
        }
        writer.save(second, 1, lockKey = sharedKey) {
            events += "second-start"
            second.value = it
            events += "second-end"
        }
        runCurrent()
        assertEquals(listOf("first-start"), events)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("first-start", "first-end", "second-start", "second-end"), events)
    }

    // --- ReadmeParser ---

    @Test
    fun readmeUrlAndLinkResolutionEnforcesCaseInsensitiveAllowlistsAndExactGithubHost() {
        val base = "https://github.com/owner/repo/blob/main"

        // Scheme allowlist & case insensitivity for image/media URLs
        assertEquals("https://example.com/a.png", resolveReadmeUrl("HTTPS://example.com/a.png", base, dark = false))
        assertEquals("http://example.com/a.png", resolveReadmeUrl("HTTP://example.com/a.png", base, dark = false))
        assertNull(resolveReadmeUrl("file:///etc/passwd", base, dark = false))
        assertNull(resolveReadmeUrl("FILE:///etc/passwd", base, dark = false))
        assertNull(resolveReadmeUrl("content://com.example/secret", base, dark = false))
        assertNull(resolveReadmeUrl("data:image/png;base64,AAAA", base, dark = false))
        assertNull(resolveReadmeUrl("javascript:alert(1)", base, dark = false))

        // Case-insensitive link schemes
        assertEquals("HTTPS://example.com/docs", resolveReadmeLink("HTTPS://example.com/docs", base))
        assertEquals("MAILTO:dev@example.com", resolveReadmeLink("MAILTO:dev@example.com", base))
        assertNull(resolveReadmeLink("JAVASCRIPT:alert(1)", base))
        assertNull(resolveReadmeLink("file:///sdcard/a", base))

        // Exact GitHub host matching and single first /blob/ replacement
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/docs/blob/sample.png",
            resolveReadmeUrl("https://github.com/owner/repo/blob/main/docs/blob/sample.png", base, dark = false),
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/img.png",
            resolveReadmeUrl("https://www.github.com/owner/repo/blob/main/img.png", base, dark = false),
        )
        assertEquals(
            "https://notgithub.com/owner/repo/blob/main/img.png",
            resolveReadmeUrl("https://notgithub.com/owner/repo/blob/main/img.png", base, dark = false),
        )
    }

    @Test
    fun readmeBlockquotePreservesNestedBlockElements() {
        val html = """
            <blockquote>
              <p>Intro line</p>
              <ul><li>First item</li><li>Second item</li></ul>
              <pre><code>val x = 1</code></pre>
            </blockquote>
        """.trimIndent()
        val parsed = parseReadme(
            scanReadmeStructure(html),
            baseUrl = "https://github.com/example/module/blob/main",
            links = null,
            dark = false,
            annotate = { AnnotatedString(decodeHtmlEntities(it.replace(Regex("<[^>]*>"), "")).trim()) },
            plain = ::decodeHtmlEntities,
        )
        val quote = parsed.single() as ReadmeBlock.Quote
        assertEquals(4, quote.blocks.size)
        assertEquals("Intro line", (quote.blocks[0] as ReadmeBlock.Text).annotated.text)
        assertEquals("First item", (quote.blocks[1] as ReadmeBlock.Bullet).annotated.text)
        assertEquals("Second item", (quote.blocks[2] as ReadmeBlock.Bullet).annotated.text)
        assertEquals("val x = 1", (quote.blocks[3] as ReadmeBlock.Code).text)
    }

    // --- Minimal in-memory fakes ---

    private class FakeModuleRepository(private var modules: List<Module>) : ModuleRepository {
        override suspend fun getCachedIndex(): List<Module> = modules
        override suspend fun refreshIndexIfNeeded(force: Boolean): List<Module> = modules
        override fun hasFetchedIndexThisSession(): Boolean = true
        override suspend fun getIndex(force: Boolean): List<Module> = modules
        override suspend fun getDetail(packageName: String): ModuleDetail = uiDetail(uiModule(packageName))
        override suspend fun clearCache() = Unit
        override fun cacheSizeBytes(): Long = 0L
    }

    private class FakeInstalledRepository(initial: List<InstalledModule>) : InstalledModulesRepository {
        private var cached: List<InstalledModule> = initial
        var nextScan: (suspend () -> List<InstalledModule>)? = null

        override suspend fun getCachedInstalledModules(): List<InstalledModule> = cached
        override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> {
            val result = nextScan?.invoke() ?: cached
            cached = result
            return result
        }
        override suspend fun getInstalledModule(packageName: String): InstalledModule? =
            cached.firstOrNull { it.packageName == packageName }
    }

    private class FakeExploreRepository(
        initialSeenAt: Map<String, Long> = emptyMap(),
        initialSnapshot: ExploreSnapshot = ExploreSnapshot(),
    ) : ExploreRepository {
        private val backing = MutableStateFlow(ExploreState(initialSeenAt, initialSnapshot))
        var saveSnapshotCalls = 0
        var lastSavedPackages: List<String> = emptyList()

        override val seenAt: Flow<Map<String, Long>> = backing.map { it.seenAt }
        override val snapshot: Flow<ExploreSnapshot> = backing.map { it.snapshot }
        override val state: Flow<ExploreState> = backing

        override suspend fun markSeen(packageName: String, nowMillis: Long) {
            backing.update { it.copy(seenAt = it.seenAt + (packageName to nowMillis)) }
        }

        override suspend fun saveSnapshot(
            packages: List<String>,
            recentAnchorPackage: String?,
            starredAnchorPackage: String?,
        ) {
            saveSnapshotCalls++
            lastSavedPackages = packages
            backing.update {
                it.copy(snapshot = ExploreSnapshot(packages, recentAnchorPackage, starredAnchorPackage))
            }
        }

        override suspend fun saveAnchor(tabIndex: Int, packageName: String?) = Unit

        override suspend fun clearSeen() {
            backing.value = ExploreState(emptyMap(), ExploreSnapshot())
        }

        override suspend fun resetSeenAndSaveSnapshot(
            packages: List<String>,
            recentAnchorPackage: String?,
            starredAnchorPackage: String?,
        ) {
            saveSnapshotCalls++
            lastSavedPackages = packages
            backing.value = ExploreState(
                seenAt = emptyMap(),
                snapshot = ExploreSnapshot(packages, recentAnchorPackage, starredAnchorPackage),
            )
        }
    }

    private class FakeLibraryRepository(
        initialLinks: Map<String, String> = emptyMap(),
    ) : LibraryRepository {
        override val favourites: Flow<List<String>> = MutableStateFlow(emptyList())
        override val skippedUpdates: Flow<Map<String, SkippedVersion>> = MutableStateFlow(emptyMap())
        override val ignoredUpdates: Flow<Set<String>> = MutableStateFlow(emptySet())
        override val ignoredModules: Flow<Set<String>> = MutableStateFlow(emptySet())
        override val ignoredKeywords: Flow<List<String>> = MutableStateFlow(emptyList())
        override val hiddenModules: Flow<HiddenModules> = MutableStateFlow(HiddenModules())
        override val preReleaseModules: Flow<Set<String>> = MutableStateFlow(emptySet())
        override val links: Flow<Map<String, String>> = MutableStateFlow(initialLinks)
        override val variantStates: Flow<Map<String, ModuleVariantState>> = MutableStateFlow(emptyMap())

        override suspend fun toggleFavourite(packageName: String) = Unit
        override suspend fun skipUpdate(packageName: String, version: ModuleVersion) = Unit
        override suspend fun unskipUpdate(packageName: String) = Unit
        override suspend fun clearSkippedUpdates() = Unit
        override suspend fun setUpdateCheckEnabled(packageName: String, enabled: Boolean) = Unit
        override suspend fun setModuleIgnored(packageName: String, ignored: Boolean) = Unit
        override suspend fun addIgnoredKeyword(keyword: String) = Unit
        override suspend fun removeIgnoredKeyword(keyword: String) = Unit
        override suspend fun setPreReleasesEnabled(packageName: String, enabled: Boolean) = Unit
        override suspend fun clearIgnoredUpdates() = Unit
        override suspend fun linkModule(installedPackage: String, repoPackage: String) = Unit
        override suspend fun unlinkModule(installedPackage: String) = Unit
        override suspend fun clearVariantState(packageName: String) = Unit
        override suspend fun setExplicitPreference(packageName: String, signature: VariantSignature) = Unit
        override suspend fun seedVariantState(packageName: String, state: ModuleVariantState) = Unit
        override suspend fun recordInstallResult(packageName: String, ok: Boolean, signature: VariantSignature?) = Unit
        override suspend fun recordConfirmedInstall(packageName: String, record: ConfirmedInstallRecord) = Unit
        override suspend fun invalidateConfirmedInstall(packageName: String, expected: ConfirmedInstallRecord) = Unit
        override suspend fun migratePreferredVariants() = Unit
        override suspend fun dropNotApplicableVerdicts() = Unit
        override suspend fun snapshot(): LibraryBackup = LibraryBackup()
        override suspend fun restore(backup: LibraryBackup, mode: LibraryRestoreMode) = Unit
        override suspend fun restoreIfUnchanged(backup: LibraryBackup, expectedHash: String): Boolean = true
    }

    private class FakeSettingsRepository : SettingsRepository {
        override val rootInstall: Flow<Boolean> = MutableStateFlow(false)
        override val themeMode: Flow<ThemeMode> = MutableStateFlow(ThemeMode.SYSTEM)
        override val themePalette: Flow<ThemePalette> = MutableStateFlow(ThemePalette.TEAL)
        override val amoled: Flow<Boolean> = MutableStateFlow(true)
        override val dynamicColor: Flow<Boolean> = MutableStateFlow(false)
        override val onboardingComplete: Flow<Boolean> = MutableStateFlow(true)
        override val preferredMirror: Flow<String> = MutableStateFlow("")
        override val translationSettings: Flow<TranslationSettings> = MutableStateFlow(TranslationSettings())
        override val maxConcurrentDownloads: Flow<Int> = MutableStateFlow(3)
        override val downloadRetentionWeeks: Flow<Int> = MutableStateFlow(0)
        override val updateMode: Flow<UpdateMode> = MutableStateFlow(UpdateMode.OFF)
        override val checkIntervalHours: Flow<Int> = MutableStateFlow(12)
        override val wifiOnly: Flow<Boolean> = MutableStateFlow(true)
        override val hideLauncherIcon: Flow<Boolean> = MutableStateFlow(false)
        override val exploreMode: Flow<ExploreMode> = MutableStateFlow(ExploreMode.OFF)
        override val exploreCooldownDays: Flow<Int> = MutableStateFlow(ExploreCooldown.DEFAULT_DAYS)
        override val downloadLocation: Flow<String> = MutableStateFlow("")
        override val notifiedUpdateSignature: Flow<String> = MutableStateFlow("")
        override val lastBackgroundCheckAt: Flow<Long> = MutableStateFlow(0L)
        override val webDavSettings: Flow<WebDavSettings> = MutableStateFlow(WebDavSettings())
        override val webDavAutoSync: Flow<Boolean> = MutableStateFlow(false)
        override val webDavIntervalHours: Flow<Int> = MutableStateFlow(24)
        override val webDavSyncState: Flow<WebDavSyncState> = MutableStateFlow(WebDavSyncState())
        override val webDavEncryptedPassword: Flow<String> = MutableStateFlow("")

        override suspend fun setRootInstall(enabled: Boolean) = Unit
        override suspend fun setThemeMode(mode: ThemeMode) = Unit
        override suspend fun setThemePalette(palette: ThemePalette) = Unit
        override suspend fun setAmoled(enabled: Boolean) = Unit
        override suspend fun setDynamicColor(enabled: Boolean) = Unit
        override suspend fun setOnboardingComplete(complete: Boolean) = Unit
        override suspend fun setTranslationSettings(settings: TranslationSettings) = Unit
        override suspend fun setPreferredMirror(host: String) = Unit
        override suspend fun setMaxConcurrentDownloads(count: Int) = Unit
        override suspend fun setDownloadRetentionWeeks(weeks: Int) = Unit
        override suspend fun setUpdateMode(mode: UpdateMode) = Unit
        override suspend fun setCheckIntervalHours(hours: Int) = Unit
        override suspend fun setWifiOnly(enabled: Boolean) = Unit
        override suspend fun setHideLauncherIcon(hidden: Boolean) = Unit
        override suspend fun setExploreMode(mode: ExploreMode) = Unit
        override suspend fun setExploreCooldownDays(days: Int) = Unit
        override suspend fun setDownloadLocation(treeUri: String) = Unit
        override suspend fun setNotifiedUpdateSignature(signature: String) = Unit
        override suspend fun setLastBackgroundCheckAt(timestampMillis: Long) = Unit
        override suspend fun saveWebDavConfig(
            serverUrl: String,
            username: String,
            encryptedPassword: String?,
            configFingerprint: String,
            configLocalHash: String,
        ) = Unit
        override suspend fun setWebDavAutoSync(enabled: Boolean) = Unit
        override suspend fun setWebDavIntervalHours(hours: Int) = Unit
        override suspend fun setWebDavSyncState(state: WebDavSyncState) = Unit
        override suspend fun backupSnapshot(): SettingsBackup = SettingsBackup()
        override suspend fun restoreBackup(backup: SettingsBackup) = Unit
        override suspend fun restoreBackupIfUnchanged(backup: SettingsBackup, expectedHash: String): Boolean = true
    }
}

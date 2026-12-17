package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.probe.AxmlParser
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledCatalog
import io.github.tophtab.lspstore.domain.model.InstalledCopies
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.RepositoryIndex
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.installAction
import io.github.tophtab.lspstore.domain.model.sha256Hex
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdatePlan
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.ModuleInstallPreparer
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.usecase.ResolveVariantUseCase
import io.github.tophtab.lspstore.domain.usecase.pendingInstallLanded
import io.github.tophtab.lspstore.domain.usecase.resolveHistoryChangelogs
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantDecision
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.parseTraits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

class DomainInstallHardeningTest {

    private fun asset(name: String, size: Long = 1024L) = ReleaseAsset(
        name = name,
        downloadUrl = "https://example.invalid/$name",
        fallbackUrl = null,
        size = size,
        downloadCount = 0,
        contentType = null,
    )

    private fun release(
        tag: String,
        publishedAt: String? = null,
        descriptionHtml: String? = null,
        isPrerelease: Boolean = false,
        assets: List<ReleaseAsset> = listOf(asset("module-$tag.apk")),
    ) = Release(
        tagName = tag,
        name = tag,
        url = null,
        isPrerelease = isPrerelease,
        publishedAt = publishedAt?.let(Instant::parse),
        descriptionHtml = descriptionHtml,
        version = ModuleVersion.parse(tag),
        assets = assets,
    )

    private fun module(
        pkg: String = "com.example.mod",
        latestRelease: ModuleVersion? = ModuleVersion.parse("10-1.0"),
        latestBetaRelease: ModuleVersion? = null,
        latestSnapshotRelease: ModuleVersion? = null,
        latestReleaseTime: String? = null,
        latestBetaReleaseTime: String? = null,
        latestSnapshotReleaseTime: String? = null,
    ) = Module(
        packageName = pkg,
        title = "Mod",
        summary = "Summary",
        url = null,
        homepageUrl = null,
        sourceUrl = null,
        updatedAt = latestReleaseTime?.let(Instant::parse),
        stars = 10,
        contributor = "dev",
        contributorAvatarUrl = null,
        latestRelease = latestRelease,
        latestBetaRelease = latestBetaRelease,
        latestSnapshotRelease = latestSnapshotRelease,
        latestReleaseTime = latestReleaseTime,
        latestBetaReleaseTime = latestBetaReleaseTime,
        latestSnapshotReleaseTime = latestSnapshotReleaseTime,
    )

    private fun detail(
        mod: Module = module(),
        releases: List<Release> = emptyList(),
    ) = ModuleDetail(
        module = mod,
        readmeHtml = null,
        collaborators = emptyList(),
        scope = emptyList(),
        releases = releases,
        betaReleases = emptyList(),
        snapshotReleases = emptyList(),
        sourceUrl = null,
        homepageUrl = null,
    )

    @Test
    fun batchInstallReleasesQueuedPreparedItemsWhenStoppedEarly() = runBlocking {
        val registry = InstallTaskRegistry()
        val abandoned = mutableListOf<String>()
        val firstInstallStarted = CompletableDeferred<Unit>()
        val releaseFirstInstall = CompletableDeferred<Unit>()
        var active = true

        val m1 = module("com.example.one")
        val m2 = module("com.example.two")
        val i1 = InstalledModule("com.example.one", 1, "1.0", "One", true, null)
        val i2 = InstalledModule("com.example.two", 1, "1.0", "Two", true, null)
        val updates = listOf(
            UpdateInfo(m1, i1, ModuleVersion.parse("2-2.0")!!),
            UpdateInfo(m2, i2, ModuleVersion.parse("2-2.0")!!),
        )

        val useCase = BatchInstallUseCase(
            prepareInstall = object : ModuleInstallPreparer {
                override suspend fun prepare(
                    info: UpdateInfo,
                    includePreReleases: Boolean,
                    state: ModuleVariantState,
                    onAssetResolved: (ReleaseAsset) -> Unit,
                    onProgress: (Long, Long) -> Unit,
                ): PreparedInstall = PreparedInstall.Ready(
                    info = info,
                    asset = asset("${info.module.packageName}.apk"),
                    file = File("${info.module.packageName}.apk"),
                )
            },
            installPrepared = object : ModuleInstaller {
                override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome {
                    if (prepared.info.module.packageName == "com.example.one") {
                        firstInstallStarted.complete(Unit)
                        releaseFirstInstall.await()
                        active = false
                    }
                    return InstallOutcome.Completed
                }
            },
            abandonDownload = { abandoned += it.name },
            downloadSlots = DownloadSlots { 2 },
            registry = registry,
        )

        val control = useCase.newControl()
        val job = launch {
            useCase.run(
                targets = updates,
                control = control,
                includePreReleases = { false },
                variantStates = emptyMap(),
                isActive = { active },
                onItem = { _, _ -> },
            )
        }
        firstInstallStarted.await()
        // Wait briefly so the second item is prepared and sitting in the channel.
        delay(50)
        releaseFirstInstall.complete(Unit)
        job.join()

        assertTrue("second queued asset should be abandoned", "com.example.two.apk" in abandoned)
        assertTrue("all registry claims must be released", registry.runningPackages().isEmpty())
    }

    @Test
    fun batchInstallPreservesPendingConfirmationTaskOnCompletion() = runBlocking {
        val registry = InstallTaskRegistry()
        val m1 = module("com.example.delegated")
        val i1 = InstalledModule("com.example.delegated", 1, "1.0", "Delegated", true, null)
        val updates = listOf(UpdateInfo(m1, i1, ModuleVersion.parse("2-2.0")!!))

        val useCase = BatchInstallUseCase(
            prepareInstall = object : ModuleInstallPreparer {
                override suspend fun prepare(
                    info: UpdateInfo,
                    includePreReleases: Boolean,
                    state: ModuleVariantState,
                    onAssetResolved: (ReleaseAsset) -> Unit,
                    onProgress: (Long, Long) -> Unit,
                ): PreparedInstall = PreparedInstall.Ready(info, File("delegated.apk"), asset("delegated.apk"))
            },
            installPrepared = object : ModuleInstaller {
                override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome {
                    registry.stage(requireNotNull(prepared.taskId), InstallStage.PENDING_CONFIRMATION)
                    return InstallOutcome.DelegatedToSystem
                }
            },
            abandonDownload = {},
            downloadSlots = DownloadSlots { 1 },
            registry = registry,
        )

        useCase.run(
            targets = updates,
            control = useCase.newControl(),
            includePreReleases = { false },
            variantStates = emptyMap(),
            isActive = { true },
            onItem = { _, _ -> },
        )

        assertTrue(registry.isRunning("com.example.delegated"))
        assertEquals(1, registry.pendingIds().size)
    }

    @Test
    fun batchInstallCancelsRenamedVariantByInstalledPackageName() = runBlocking {
        val registry = InstallTaskRegistry()
        val m1 = module("com.repo.pkg")
        val i1 = InstalledModule("com.installed.variant", 1, "1.0", "Renamed", true, null)
        val updates = listOf(UpdateInfo(m1, i1, ModuleVersion.parse("2-2.0")!!))
        val started = CompletableDeferred<Unit>()
        var latestState = BatchInstallState(BatchInstallPhase.QUEUED)

        val useCase = BatchInstallUseCase(
            prepareInstall = object : ModuleInstallPreparer {
                override suspend fun prepare(
                    info: UpdateInfo,
                    includePreReleases: Boolean,
                    state: ModuleVariantState,
                    onAssetResolved: (ReleaseAsset) -> Unit,
                    onProgress: (Long, Long) -> Unit,
                ): PreparedInstall = PreparedInstall.Ready(info, File("renamed.apk"), asset("renamed.apk"))
            },
            installPrepared = object : ModuleInstaller {
                override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome {
                    started.complete(Unit)
                    delay(5_000)
                    return InstallOutcome.Completed
                }
            },
            abandonDownload = {},
            downloadSlots = DownloadSlots { 1 },
            registry = registry,
        )

        val control = useCase.newControl()
        val runJob = launch {
            useCase.run(
                targets = updates,
                control = control,
                includePreReleases = { false },
                variantStates = emptyMap(),
                isActive = { true },
                onItem = { pkg, transform ->
                    if (pkg == "com.repo.pkg") {
                        latestState = transform(latestState)
                    }
                },
            )
        }
        started.await()
        control.cancel("com.installed.variant")
        control.cancel("com.repo.pkg")
        runJob.join()

        assertEquals(BatchInstallPhase.CANCELLED, latestState.phase)
    }

    @Test
    fun pendingInstallLandedToleratesWholeSecondLastUpdateTimeTruncation() {
        val pending = PendingInstall(
            packageName = "com.example.mod",
            title = "Mod",
            versionCode = 10L,
            versionName = "1.0",
            assetName = "mod.apk",
            createdAt = 10_950L,
            previousLastUpdateTime = 5_000L,
        )
        // PackageManager truncated 10_950ms down to 10_000ms (same second).
        assertTrue(pendingInstallLanded(pending, 10L, 10_000L, "1.0"))
        // Earlier than the floored second is still rejected.
        assertFalse(pendingInstallLanded(pending, 10L, 9_999L, "1.0"))
        // Must still advance past previousLastUpdateTime.
        assertFalse(pendingInstallLanded(pending.copy(previousLastUpdateTime = 10_000L), 10L, 10_000L, "1.0"))
    }

    @Test
    fun backgroundUpdatePlanExcludesPendingRenamedVariantsByRepoPackage() {
        val m1 = module("com.repo.renamed", latestRelease = ModuleVersion.parse("2-2.0"))
        val installed = InstalledModule("com.installed.renamed", 1, "1.0", "Renamed", true, null)
        val update = UpdateInfo(m1, installed, ModuleVersion.parse("2-2.0")!!)
        val filtered = BackgroundUpdatePlan.autoUpdateTargets(
            updates = listOf(update),
            pendingPackages = setOf("com.repo.renamed"),
            runningPackages = emptySet(),
        )
        assertTrue(filtered.isEmpty())
    }

    @Test
    fun singleApkSameCodeRepublishedReleaseShowsUpdateAction() {
        val installed = InstalledModule(
            packageName = "com.example.mod",
            versionCode = 100L,
            versionName = "1.0.0",
            label = "Mod",
            isXposedModule = true,
            description = null,
            lastUpdateTime = Instant.parse("2026-04-01T00:00:00Z").toEpochMilli(),
        )
        val target = ResolvedInstallTarget(
            releaseTag = "100-1.0.1",
            releaseVersion = ModuleVersion.parse("100-1.0.1"),
            publishedAt = "2026-04-02T00:00:00Z",
            asset = asset("mod.apk"),
            signature = VariantSignature(),
            apkVersionCode = null,
        )
        assertEquals(InstallAction.UPDATE, installAction(target, installed, state = null))
    }

    @Test
    fun moduleLatestForBooleanDelegatesToChannelAndDoesNotBorrowStableTimestamp() {
        val m = module(
            latestRelease = ModuleVersion.parse("10-1.0"),
            latestBetaRelease = ModuleVersion.parse("12-1.2-beta"),
            latestReleaseTime = "2026-04-01T00:00:00Z",
            latestBetaReleaseTime = null,
        )
        assertEquals(m.latestFor(ReleaseChannel.PRE_RELEASE), m.latestFor(true))
        assertEquals(m.latestTimeFor(ReleaseChannel.PRE_RELEASE), m.latestTimeFor(true))
        assertNull(m.latestTimeFor(true))
    }

    @Test
    fun moduleDetailReleaseForUpdatePicksHighestFallbackRelease() {
        val moduleDetail = detail(
            mod = module(latestRelease = ModuleVersion.parse("10-1.0")),
            releases = listOf(
                release("15-1.5", publishedAt = "2026-01-01T00:00:00Z"),
                release("25-2.5", publishedAt = "2026-03-01T00:00:00Z"),
                release("20-2.0", publishedAt = "2026-02-01T00:00:00Z"),
            ),
        )
        val requested = ModuleVersion.parse("12-1.2")!!
        assertEquals("25-2.5", moduleDetail.releaseForUpdate(requested, ReleaseChannel.STABLE)?.tagName)
    }

    @Test
    fun variantTraitsParsesMultiAbiX86AndDevPackageDebugSuffix() {
        val multi = parseTraits("module-x86-x86_64-release.apk")
        assertEquals(setOf("x86", "x86_64"), multi.abis)

        assertFalse(parseTraits("dev.example.module-release.apk").debugName)
        assertTrue(parseTraits("dev.example.module-debug.apk").debugName)
    }

    @Test
    fun resolveVariantProbesUncachedAssetsBeyondCachePrefixAndProbesSeededAbiSignature() = runBlocking {
        val device = DeviceProfile(36, listOf("arm64-v8a"))
        val names = listOf("a.apk", "b.apk", "c.apk", "d.apk", "e.apk", "f.apk")
        val release = release("2-2.0", assets = names.map { asset(it) })
        val cached = names.take(5).associateWith { ApkMeta(packageName = "com.other", hasXposedDeclaration = true) }
        val fetched = mutableListOf<String>()
        val probe = object : ApkProbe {
            override suspend fun cached(asset: ReleaseAsset): ApkMeta? = cached[asset.name]
            override suspend fun fetch(asset: ReleaseAsset): ApkMeta? {
                fetched += asset.name
                return ApkMeta(packageName = "com.installed.mod", hasXposedDeclaration = true)
            }
        }
        val state = ModuleVariantState(
            status = ModuleVariantState.Status.TRUSTED,
            signature = VariantSignature(abi = "arm64-v8a"),
        )
        val resolution = ResolveVariantUseCase(probe, maxProbes = 5).resolve(
            release = release,
            state = state,
            device = device,
            expectedPackage = "com.repo.mod",
            installed = InstalledVariantHint("com.installed.mod"),
        )
        assertEquals(listOf("f.apk"), fetched)
        assertEquals("f.apk", (resolution.decision as VariantDecision.Pick).asset.name)
    }

    @Test
    fun resolveHistoryChangelogsExcludesNewerReleasesSharingSameVersionCode() {
        val moduleDetail = detail(
            releases = listOf(
                release("10-1.0.2", publishedAt = "2026-04-03T00:00:00Z", descriptionHtml = "<p>Newer hotfix</p>"),
                release("10-1.0.1", publishedAt = "2026-04-02T00:00:00Z", descriptionHtml = "<p>Target release</p>"),
                release("9-0.9.0", publishedAt = "2026-04-01T00:00:00Z", descriptionHtml = "<p>Previous release</p>"),
            ),
        )
        val entry = InstallHistoryEntry.create(
            repoPackageName = "com.example.mod",
            packageName = "com.example.mod",
            title = "Mod",
            source = InstallSource.MANUAL,
            succeeded = true,
            previousVersionCode = 9L,
            previousVersionName = "0.9.0-unlisted",
            versionCode = 10L,
            versionName = "1.0.1",
            releaseTag = "10-1.0.1",
            timestamp = 1_000L,
        )
        val sections = resolveHistoryChangelogs(entry, moduleDetail)
        assertEquals(listOf("10-1.0.1"), sections.map { it.tagName })
    }

    @Test
    fun installedCatalogDropsStaleNonXposedConfirmedInstall() {
        val ordinaryApp = InstalledModule(
            packageName = "com.ordinary.app",
            versionCode = 20L,
            versionName = "2.0",
            label = "Ordinary",
            isXposedModule = false,
            description = null,
            lastUpdateTime = 2_000L,
        )
        val staleRecord = ConfirmedInstallRecord(
            target = ResolvedInstallTarget("10-1.0", ModuleVersion.parse("10-1.0"), null, asset("a.apk"), VariantSignature()),
            packageName = "com.ordinary.app",
            versionCode = 10L,
            versionName = "1.0",
            lastUpdateTime = 1_000L,
        )
        val catalog = InstalledCatalog.build(
            repository = RepositoryIndex.build(listOf(module("com.repo.mod"))),
            copies = InstalledCopies.build(listOf(ordinaryApp), emptyMap()),
            variantStates = mapOf(
                "com.repo.mod" to ModuleVariantState(
                    status = ModuleVariantState.Status.TRUSTED,
                    signature = VariantSignature(packageName = "com.ordinary.app"),
                    confirmedInstall = staleRecord,
                ),
            ),
        )
        assertTrue(catalog.modules.isEmpty())
    }

    @Test
    fun systemInstallSerializerTimeoutCasDoesNotClobberFreshHolder() = runBlocking {
        val serializer = SystemInstallSerializer()
        serializer.awaitFreeAndMarkPending("pkg.a", timeoutMs = 1_000L, taskId = "t1")

        val waiter = async(Dispatchers.Default) {
            serializer.awaitFreeAndMarkPending("pkg.c", timeoutMs = 50L, taskId = "t3")
        }
        delay(20)
        // Release pkg.a and immediately let pkg.b claim legitimately before pkg.c times out.
        serializer.markCompleted("pkg.a", taskId = "t1")
        serializer.awaitFreeAndMarkPending("pkg.b", timeoutMs = 1_000L, taskId = "t2")

        delay(80)
        serializer.markCompleted("pkg.b", taskId = "t2")
        waiter.await()
        assertTrue(serializer.isHeldBy("pkg.c"))
        serializer.markCompleted("pkg.c", taskId = "t3")
        assertFalse(serializer.isHeldBy("pkg.c"))
    }

    @Test
    fun axmlParserRejectsMalformedStringPoolBoundsWithoutCrashing() {
        // XML header (8 bytes) + STRING_POOL chunk claiming huge string count & bogus offsets.
        val bytes = byteArrayOf(
            0x03, 0x00, 0x08, 0x00, 0x24, 0x00, 0x00, 0x00,
            0x01, 0x00, 0x1C, 0x00, 0x1C, 0x00, 0x00, 0x00,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F, // count
            0x00, 0x00, 0x00, 0x00, // styleCount
            0x00, 0x01, 0x00, 0x00, // flags (UTF-8)
            0xFF.toByte(), 0x00, 0x00, 0x00, // stringsStart past chunk end
            0x00, 0x00, 0x00, 0x00, // stylesStart
        )
        assertNull(AxmlParser.parse(bytes))
    }

    @Test
    fun sha256HexProducesExpectedDigest() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            sha256Hex("hello"),
        )
        assertEquals("2cf24dba5fb0a30e", sha256Hex("hello", byteCount = 8))
    }
}

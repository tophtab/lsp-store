package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.ApkInstallDriver
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallConfirmation
import io.github.tophtab.lspstore.data.install.InstallExecution
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.ModuleInstallPreparer
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class InstallHistoryRecordingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Suppress("UNCHECKED_CAST")
    private fun <T> fake(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    private class FakeHistory : InstallHistoryRepository {
        val recorded = mutableListOf<InstallHistoryEntry>()
        private val flow = MutableStateFlow<List<InstallHistoryEntry>>(emptyList())
        override val entries: Flow<List<InstallHistoryEntry>> = flow
        override suspend fun record(entry: InstallHistoryEntry) {
            recorded.add(0, entry)
            flow.value = recorded.toList()
        }
        override suspend fun clear() {
            recorded.clear()
            flow.value = emptyList()
        }
    }

    @Test
    fun confirmedInstallRecordsSuccessOnceAndCancelRecordsNothing() = runTest {
        val history = FakeHistory()
        val states = MutableStateFlow<Map<String, ModuleVariantState>>(emptyMap())
        val pending = MutableStateFlow<Map<String, PendingInstall>>(emptyMap())
        val registry = InstallTaskRegistry()
        val serializer = SystemInstallSerializer()
        var installed: InstalledModule? = null

        val library = fake(LibraryRepository::class.java) { name, _ ->
            when (name) {
                "getVariantStates" -> states
                "linkModule", "recordConfirmedInstall", "recordInstallResult" -> Unit
                else -> error("Unexpected library call $name")
            }
        }
        val pendingRepo = fake(PendingInstallRepository::class.java) { name, args ->
            when (name) {
                "getPending" -> pending
                "clearIfCurrent" -> {
                    val entry = args[0] as PendingInstall
                    val match = pending.value[entry.packageName] == entry
                    if (match) pending.value = pending.value - entry.packageName
                    match
                }
                else -> error("Unexpected pending call $name")
            }
        }
        val confirmation = InstallConfirmation(
            library = library,
            pendingRepository = pendingRepo,
            registry = registry,
            serializer = serializer,
            history = history,
            clock = { 9_999L },
        ) { pkg -> installed?.takeIf { it.packageName == pkg } }

        val asset = ReleaseAsset("mod-1.5.apk", "https://example.invalid/a", null, 10, 0, null)
        val target = ResolvedInstallTarget(
            releaseTag = "15-1.5",
            releaseVersion = ModuleVersion(15, "1.5", "15-1.5"),
            publishedAt = "2026-11-15T00:00:00Z",
            asset = asset,
            signature = VariantSignature.ofAsset(asset.name),
            apkPackageName = "io.example.mod",
            apkVersionCode = 15,
            apkVersionName = "1.5",
        )

        // Cancelled pending entry must never create a history record.
        val cancelTaskId = requireNotNull(registry.claim("io.example.mod", "io.example.mod"))
        val cancelled = PendingInstall(
            packageName = "io.example.mod",
            repoPackageName = "io.example.mod",
            title = "Example",
            versionCode = 15,
            versionName = "1.5",
            assetName = asset.name,
            createdAt = 100L,
            taskId = cancelTaskId,
            target = target,
            previousLastUpdateTime = 50L,
            previousVersionCode = 12,
            previousVersionName = "1.2",
            source = InstallSource.AUTO,
        )
        pending.value = mapOf("io.example.mod" to cancelled)
        assertTrue(confirmation.cancel(cancelled))
        assertTrue(history.recorded.isEmpty())

        // Confirmed entry writes exactly one history record.
        val taskId = requireNotNull(registry.claim("io.example.mod", "io.example.mod"))
        val entry = cancelled.copy(taskId = taskId)
        pending.value = mapOf("io.example.mod" to entry)
        registry.stage(taskId, InstallStage.PENDING_CONFIRMATION)
        installed = InstalledModule("io.example.mod", 15, "1.5", "Example", true, null, lastUpdateTime = 200L)

        assertTrue(confirmation.confirm(entry))
        assertFalse(confirmation.confirm(entry))

        assertEquals(1, history.recorded.size)
        val record = history.recorded.single()
        assertTrue(record.succeeded)
        assertEquals(InstallAction.UPDATE, record.action)
        assertEquals(InstallSource.AUTO, record.source)
        assertEquals("1.2", record.previousVersionName)
        assertEquals("1.5", record.versionName)
        assertEquals("15-1.5", record.releaseTag)
        assertEquals(9_999L, record.timestamp)
    }

    @Test
    fun installExecutionFailureRecordsFailedHistoryEntryWithPreviousVersion() = runTest {
        val history = FakeHistory()
        val states = MutableStateFlow<Map<String, ModuleVariantState>>(emptyMap())
        val pending = MutableStateFlow<Map<String, PendingInstall>>(emptyMap())
        val registry = InstallTaskRegistry()
        val serializer = SystemInstallSerializer()
        val existing = InstalledModule("io.example.mod", 12, "1.2", "Example", true, null, lastUpdateTime = 50L)

        val settings = fake(SettingsRepository::class.java) { name, _ ->
            check(name == "getRootInstall")
            flowOf(true)
        }
        val library = fake(LibraryRepository::class.java) { name, _ ->
            when (name) {
                "getVariantStates" -> states
                "recordInstallResult" -> Unit
                else -> error("Unexpected library call $name")
            }
        }
        val pendingRepo = fake(PendingInstallRepository::class.java) { name, args ->
            when (name) {
                "getPending" -> pending
                "markPending" -> {
                    val entry = args[0] as PendingInstall
                    pending.value = mapOf(entry.packageName to entry)
                    Unit
                }
                "clearIfCurrent" -> {
                    val entry = args[0] as PendingInstall
                    val match = pending.value[entry.packageName] == entry
                    if (match) pending.value = emptyMap()
                    match
                }
                else -> error("Unexpected pending call $name")
            }
        }
        val driver = object : ApkInstallDriver {
            override suspend fun install(file: File, useRoot: Boolean, allowUi: Boolean): InstallOutcome =
                InstallOutcome.Failure("INSTALL_FAILED_UPDATE_INCOMPATIBLE")
            override suspend fun invalidateDownload(asset: ReleaseAsset) = Unit
        }
        val confirmation = InstallConfirmation(library, pendingRepo, registry, serializer, history, { 5_000L }) {
            existing.takeIf { mod -> mod.packageName == it }
        }
        val execution = InstallExecution(driver, settings, library, pendingRepo, serializer, registry, confirmation, history, { 5_000L })

        val apk = File(tempFolder.root, "mod.apk").apply { writeText("not-a-zip") }
        val asset = ReleaseAsset("mod-1.5.apk", "https://example.invalid/a", null, 10, 0, null)
        val taskId = requireNotNull(registry.claim("io.example.mod", "io.example.mod"))
        val outcome = execution.install(
            repo = "io.example.mod",
            title = "Example",
            asset = asset,
            file = apk,
            installedPackage = "io.example.mod",
            target = ResolvedInstallTarget("15-1.5", ModuleVersion(15, "1.5", "15-1.5"), null, asset, VariantSignature.ofAsset(asset.name)),
            taskId = taskId,
            versionCode = 15,
            versionName = "1.5",
            allowUi = false,
            source = InstallSource.AUTO,
        )

        assertTrue(outcome is InstallOutcome.Failure)
        assertEquals(1, history.recorded.size)
        val record = history.recorded.single()
        assertFalse(record.succeeded)
        assertEquals(InstallAction.UPDATE, record.action)
        assertEquals(InstallSource.AUTO, record.source)
        assertEquals("1.2", record.previousVersionName)
        assertEquals("1.5", record.versionName)
        assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", record.errorMessage)
    }

    @Test
    fun batchPrepareFailureInvokesCallbackOnceWhileInstallFailureDoesNot() = runTest {
        val prepareFailures = mutableListOf<Pair<String, String?>>()
        val asset = ReleaseAsset("mod.apk", "https://example.invalid/a", null, 10, 0, null)
        val modA = UpdateInfo(
            module = Module("io.a", "Mod A", null, null, null, null, null, 0, null, null, ModuleVersion(2, "2.0", "2-2.0"), null, null, null),
            installed = InstalledModule("io.a", 1, "1.0", "Mod A", true, null),
            latest = ModuleVersion(2, "2.0", "2-2.0"),
        )
        val modB = UpdateInfo(
            module = Module("io.b", "Mod B", null, null, null, null, null, 0, null, null, ModuleVersion(2, "2.0", "2-2.0"), null, null, null),
            installed = InstalledModule("io.b", 1, "1.0", "Mod B", true, null),
            latest = ModuleVersion(2, "2.0", "2-2.0"),
        )
        val fileB = File(tempFolder.root, "b.apk").apply { writeText("x") }
        val preparer = object : ModuleInstallPreparer {
            override suspend fun prepare(
                info: UpdateInfo,
                includePreReleases: Boolean,
                state: ModuleVariantState,
                onAssetResolved: (ReleaseAsset) -> Unit,
                onProgress: (Long, Long) -> Unit,
            ): PreparedInstall = if (info.module.packageName == "io.a") {
                PreparedInstall.Failed(info, "Network timeout")
            } else {
                PreparedInstall.Ready(info, fileB, asset)
            }
        }
        val installer = object : ModuleInstaller {
            override suspend fun install(prepared: PreparedInstall.Ready): InstallOutcome =
                InstallOutcome.Failure("Signature mismatch")
        }
        val useCase = BatchInstallUseCase(
            prepareInstall = preparer,
            installPrepared = installer,
            abandonDownload = {},
            downloadSlots = DownloadSlots { 2 },
            onPrepareFailure = { info, detail -> prepareFailures += info.module.packageName to detail },
        )

        val result = useCase.run(
            targets = listOf(modA, modB),
            control = useCase.newControl(),
            includePreReleases = { false },
            variantStates = emptyMap(),
            isActive = { true },
            onItem = { _, _ -> },
        )

        assertEquals(2, result.failures.size)
        assertEquals(listOf("io.a" to "Network timeout"), prepareFailures)
    }
}

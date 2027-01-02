package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.install.InstallIdentity
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallStage
import io.github.tophtab.lspstore.data.install.MAX_MANIFEST_BYTES
import io.github.tophtab.lspstore.data.install.assetCacheKey
import io.github.tophtab.lspstore.data.install.readInstallIdentity
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.usecase.asModuleInstaller
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class InstallConfirmationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private suspend fun InstallPipelineHarness.begin(
        withTarget: Boolean = true,
        repo: String = "repo",
        actual: String = "actual",
    ): PendingInstall {
        val id = requireNotNull(registry.claim(repo, actual))
        val target = uiTarget("4571-release", uiAsset("OS2_module.apk"), apkPackage = actual, apkCode = 4559, apkName = "os2")
        val entry =
            uiPending(
                packageName = actual,
                repoPackage = repo,
                versionCode = 4559,
                versionName = "os2",
                createdAt = 100L,
                previousLastUpdateTime = 50L,
                taskId = id,
                target = target.takeIf { withTarget },
            )
        pending.value = mapOf(actual to entry)
        registry.stage(id, InstallStage.PENDING_CONFIRMATION)
        serializer.awaitFreeAndMarkPending(actual, taskId = id)
        return entry
    }

    private fun apkWithManifest(manifest: RangeProbeTest.ManifestFixture): File =
        tempFolder.newFile("app-${System.nanoTime()}.apk").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(manifest.bytes())
                zip.closeEntry()
            }
        }

    @Test
    fun confirmationWritesSourceBeforeClearingAndKeepsExplicitPreference() =
        runTest {
            val harness = InstallPipelineHarness()
            val entry = harness.begin()
            val preference = VariantSignature.ofAsset("OS3_module.apk")
            harness.states.value = mapOf("repo" to ModuleVariantState(explicitPreference = preference, preferenceMigrated = true))
            harness.installedLookup = { uiInstalled("actual", code = 4559, name = "os2", xposed = false, updatedAt = 101).takeIf { m -> m.packageName == it } }

            assertTrue(harness.confirmation.confirm(entry))
            assertEquals(listOf("link:actual:repo", "record", "clear"), harness.events)
            assertEquals(preference, harness.states.value["repo"]?.explicitPreference)
            assertEquals(
                entry.target,
                harness.states.value["repo"]
                    ?.confirmedInstall
                    ?.target,
            )
            assertFalse(harness.registry.isRunning("repo"))
            assertFalse(harness.serializer.isHeldBy("actual"))
            assertTrue(harness.pending.value.isEmpty())
        }

    @Test
    fun unlandedOrMismatchedPackageNeverRecordsARelease() =
        runTest {
            val harness = InstallPipelineHarness()
            val entry = harness.begin()
            val cases =
                listOf(
                    uiInstalled("actual", code = 4559, name = "os2", updatedAt = 50), // old timestamp
                    null, // missing
                    uiInstalled("actual", code = 5000, name = "os2", updatedAt = 101), // wrong code
                )
            for (observed in cases) {
                harness.installedLookup = { observed?.takeIf { m -> m.packageName == it } }
                assertFalse(harness.confirmation.confirm(entry))
                assertTrue(harness.states.value.isEmpty())
                assertTrue(harness.registry.isRunning("repo"))
            }
        }

    @Test
    fun cancellationAndLateCompletionCannotClearOrInvalidateANewTask() =
        runTest {
            val harness = InstallPipelineHarness()
            val old = harness.begin()
            var cleaned = false
            assertTrue(
                harness.confirmation.cancel(old) {
                    assertNull(harness.registry.claim("repo", "actual"))
                    assertEquals(old, harness.pending.value["actual"])
                    cleaned = true
                },
            )
            assertTrue(cleaned)

            val next = harness.begin()
            harness.installedLookup = { uiInstalled("actual", code = 4559, name = "os2", updatedAt = 101).takeIf { m -> m.packageName == it } }
            assertFalse(harness.confirmation.cancel(old) { fail("stale callback ran") })
            assertFalse(harness.confirmation.confirm(old))
            assertEquals(next, harness.pending.value["actual"])
            assertEquals(
                next.taskId,
                harness.registry.runs.value["repo"]
                    ?.taskId,
            )
            assertTrue(harness.serializer.isHeldBy("actual"))
            assertTrue(harness.states.value.isEmpty())
        }

    @Test
    fun legacyAndUnreadableTargetsSettleWithoutFabricatingProvenance() =
        runTest {
            val landed = uiInstalled("actual", code = 4559, name = "os2", updatedAt = 101)
            val legacyHarness = InstallPipelineHarness(readInstalled = { landed.takeIf { m -> m.packageName == it } })
            assertTrue(legacyHarness.confirmation.confirm(legacyHarness.begin(withTarget = false)))
            assertFalse("record" in legacyHarness.events)
            assertTrue("legacy" in legacyHarness.events)
            assertTrue(legacyHarness.states.value.isEmpty())

            val unreadableHarness = InstallPipelineHarness(readInstalled = { landed.takeIf { m -> m.packageName == it } })
            val original = unreadableHarness.begin()
            val stripped = original.copy(target = original.target?.copy(apkPackageName = null, apkVersionCode = null, apkVersionName = null))
            unreadableHarness.pending.value = mapOf(stripped.packageName to stripped)
            assertTrue(unreadableHarness.confirmation.confirm(stripped))
            assertFalse("record" in unreadableHarness.events)
            assertTrue(unreadableHarness.states.value.isEmpty())
        }

    @Test
    fun settledCallbackRunsOnlyAfterConfirmOrCancelReleasesPendingAndRegistry() =
        runTest {
            val settled = mutableListOf<PendingInstall>()
            lateinit var harness: InstallPipelineHarness
            harness =
                InstallPipelineHarness(
                    onSettled = { entry ->
                        assertFalse(harness.registry.isRunning(entry.repoPackageName ?: entry.packageName))
                        assertFalse(entry.packageName in harness.pending.value)
                        settled += entry
                    },
                )
            val first = harness.begin()
            assertFalse(harness.confirmation.confirm(first))
            assertTrue(settled.isEmpty())

            harness.installedLookup = { uiInstalled("actual", code = 4559, name = "os2", updatedAt = 101).takeIf { m -> m.packageName == it } }
            assertTrue(harness.confirmation.confirm(first))
            assertEquals(listOf(first), settled)

            val second = harness.begin()
            assertTrue(harness.confirmation.cancel(second))
            assertEquals(listOf(first, second), settled)
        }

    @Test
    fun installHistoryRecordsConfirmedSuccessAndExecutionFailureButNeverCancel() =
        runTest {
            val history = FakeInstallHistory()
            val harness = InstallPipelineHarness(history = history, clock = { 9_999L })
            val target = uiTarget("15-1.5", apkPackage = "io.example.mod", apkCode = 15, apkName = "1.5")

            val cancelId = requireNotNull(harness.registry.claim("io.example.mod", "io.example.mod"))
            val entry =
                uiPending(
                    packageName = "io.example.mod",
                    versionCode = 15,
                    versionName = "1.5",
                    createdAt = 100L,
                    previousLastUpdateTime = 50L,
                    taskId = cancelId,
                    target = target,
                    source = InstallSource.AUTO,
                ).copy(previousVersionCode = 12, previousVersionName = "1.2")
            harness.pending.value = mapOf("io.example.mod" to entry)
            assertTrue(harness.confirmation.cancel(entry))
            assertTrue(history.recorded.isEmpty())

            val confirmId = requireNotNull(harness.registry.claim("io.example.mod", "io.example.mod"))
            val active = entry.copy(taskId = confirmId)
            harness.pending.value = mapOf("io.example.mod" to active)
            harness.registry.stage(confirmId, InstallStage.PENDING_CONFIRMATION)
            harness.installedLookup = { uiInstalled("io.example.mod", code = 15, name = "1.5", updatedAt = 200L).takeIf { m -> m.packageName == it } }
            assertTrue(harness.confirmation.confirm(active))
            assertFalse(harness.confirmation.confirm(active))

            val ok = history.recorded.single()
            assertTrue(ok.succeeded)
            assertEquals(InstallAction.UPDATE, ok.action)
            assertEquals(InstallSource.AUTO, ok.source)
            assertEquals("1.2", ok.previousVersionName)
            assertEquals("1.5", ok.versionName)
            assertEquals("15-1.5", ok.releaseTag)
            assertEquals(9_999L, ok.timestamp)

            // Execution failure records failed entry with previous version.
            val failHistory = FakeInstallHistory()
            val failHarness =
                InstallPipelineHarness(
                    driver = FakeApkDriver(InstallOutcome.Failure("INSTALL_FAILED_UPDATE_INCOMPATIBLE")),
                    rootInstall = true,
                    history = failHistory,
                    readInstalled = { uiInstalled("io.example.mod", code = 12, name = "1.2", updatedAt = 50L).takeIf { m -> m.packageName == it } },
                )
            val apk = tempFolder.newFile("bad.apk").apply { writeText("not-a-zip") }
            val taskId = requireNotNull(failHarness.registry.claim("io.example.mod", "io.example.mod"))
            val outcome =
                failHarness.execution.install(
                    "io.example.mod",
                    "Example",
                    target.asset,
                    apk,
                    "io.example.mod",
                    target.copy(apkPackageName = null, apkVersionCode = null, apkVersionName = null),
                    taskId,
                    15,
                    "1.5",
                    allowUi = false,
                    source = InstallSource.AUTO,
                )
            assertTrue(outcome is InstallOutcome.Failure)
            val fail = failHistory.recorded.single()
            assertFalse(fail.succeeded)
            assertEquals(InstallAction.UPDATE, fail.action)
            assertEquals("1.2", fail.previousVersionName)
            assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", fail.errorMessage)
        }

    @Test
    fun executionTrustsDownloadedFilesAndRecordsLinksAndInvalidations() =
        runTest {
            val repoPackage = "com.example.module"
            val asset = uiAsset("module.apk")
            val info = uiUpdate(repoPackage, latest = "10-1.0", installedCode = 9)

            suspend fun runPipeline(
                driver: FakeApkDriver,
                file: File,
            ): Pair<InstallOutcome, InstallPipelineHarness> {
                lateinit var harness: InstallPipelineHarness
                harness =
                    InstallPipelineHarness(
                        driver = driver,
                        readInstalled = { pkg ->
                            harness.pending.value[pkg]?.let {
                                uiInstalled(pkg, code = it.versionCode, name = it.versionName, updatedAt = it.createdAt + 1L)
                            }
                        },
                    )
                val id = requireNotNull(harness.registry.claim(repoPackage, repoPackage))
                val outcome = harness.execution.asModuleInstaller().install(PreparedInstall.Ready(info, file, asset, taskId = id))
                return outcome to harness
            }

            // Unreadable file is still handed to installer without invalidating.
            val html = tempFolder.newFile("html.apk").apply { writeText("<html>err</html>") }
            val (o1, h1) = runPipeline(FakeApkDriver(InstallOutcome.DelegatedToSystem), html)
            assertEquals(InstallOutcome.DelegatedToSystem, o1)
            assertEquals(listOf(html), h1.driver.files)
            assertEquals(repoPackage, h1.markedPending.single().packageName)
            assertTrue(h1.driver.invalidated.isEmpty())

            // Foreign package without module declaration completes and links.
            val foreign = apkWithManifest(RangeProbeTest.ManifestFixture("com.other.app", minSdk = 99, meta = emptyMap(), provider = false))
            val (o2, h2) = runPipeline(FakeApkDriver(InstallOutcome.Completed), foreign)
            assertEquals(InstallOutcome.Completed, o2)
            assertEquals(
                "com.other.app",
                h2.results
                    .single()
                    .third
                    ?.packageName,
            )
            assertEquals(listOf("com.other.app" to repoPackage), h2.links)

            // Installer failure invalidates download.
            val (o3, h3) = runPipeline(FakeApkDriver(InstallOutcome.Failure("Installer refused")), html)
            assertEquals(InstallOutcome.Failure("Installer refused"), o3)
            assertEquals(listOf(asset), h3.driver.invalidated)

            // Delegated renamed install records archive version and defers linking until confirmation.
            val renamed = apkWithManifest(RangeProbeTest.ManifestFixture("com.other.app", versionCode = 7, meta = emptyMap()))
            val (_, h4) = runPipeline(FakeApkDriver(InstallOutcome.DelegatedToSystem), renamed)
            assertEquals("com.other.app", h4.markedPending.single().packageName)
            assertEquals(7L, h4.markedPending.single().versionCode)
            assertEquals(assetCacheKey(asset), h4.markedPending.single().downloadKey)
            assertTrue(h4.links.isEmpty())
            assertTrue(h4.results.isEmpty())
        }

    @Test
    fun readInstallIdentityParsesSmallAndExactLimitManifestsAndRejectsOversized() =
        runTest {
            val small = apkWithManifest(RangeProbeTest.ManifestFixture("com.example.canary", versionCode = 42, versionName = "1.0.0"))
            assertEquals(InstallIdentity("com.example.canary", 42L, "1.0.0"), readInstallIdentity(small))

            val base = RangeProbeTest.ManifestFixture("com.example.exact", versionCode = 7, versionName = "2.0").bytes()
            val exactLimit = apkWithRawManifest(base.copyOf(MAX_MANIFEST_BYTES))
            assertEquals(InstallIdentity("com.example.exact", 7L, "2.0"), readInstallIdentity(exactLimit))

            val overByOne = apkWithRawManifest(base.copyOf(MAX_MANIFEST_BYTES + 1))
            assertNull(readInstallIdentity(overByOne))
        }

    @Test
    fun readInstallIdentityRejectsZipBombWithDeclaredAndSpoofedSizes() =
        runTest {
            val bomb = tempFolder.newFile("bomb.apk")
            ZipOutputStream(bomb.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                val zeros = ByteArray(64 * 1024)
                repeat(32 * 1024 * 1024 / zeros.size) { zip.write(zeros) }
                zip.closeEntry()
            }
            assertTrue("expected ~32 KiB compressed bomb, got ${bomb.length()}", bomb.length() < 64 * 1024)
            assertNull(readInstallIdentity(bomb))

            // Spoof central directory uncompressed size to 100 bytes so entry.size passes the fast check
            // and the streaming read loop must abort once decompressed output exceeds MAX_MANIFEST_BYTES.
            val spoofed = tempFolder.newFile("bomb-spoofed.apk")
            val bytes = bomb.readBytes()
            patchCentralDirUncompressedSize(bytes, 100)
            spoofed.writeBytes(bytes)
            assertEquals(100L, ZipFile(spoofed).use { it.getEntry("AndroidManifest.xml").size })
            assertNull(readInstallIdentity(spoofed))
        }

    @Test
    fun concurrentInstallConflictUsesLocalizedInProgressMessage() =
        runTest {
            val harness = InstallPipelineHarness(inProgressMessage = { pkg -> "安装中:$pkg" })
            val firstId = requireNotNull(harness.registry.claim("repo.a", "com.shared.pkg"))
            val secondId = requireNotNull(harness.registry.claim("repo.b"))
            val apk = apkWithManifest(RangeProbeTest.ManifestFixture("com.shared.pkg", versionCode = 2, versionName = "1.1"))

            val outcome =
                harness.execution.install(
                    repo = "repo.b",
                    title = "Module B",
                    asset = uiAsset("mod-b.apk"),
                    file = apk,
                    installedPackage = null,
                    target = null,
                    taskId = secondId,
                )

            assertEquals(InstallOutcome.Failure("安装中:com.shared.pkg"), outcome)
            assertFalse(harness.registry.owns(secondId))
            assertTrue(harness.registry.owns(firstId))
            harness.registry.release(firstId)
        }

    private fun apkWithRawManifest(manifestBytes: ByteArray): File =
        tempFolder.newFile("raw-${System.nanoTime()}.apk").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(manifestBytes)
                zip.closeEntry()
            }
        }

    private fun patchCentralDirUncompressedSize(
        zipBytes: ByteArray,
        newSize: Int,
    ) {
        for (i in 0..zipBytes.size - 28) {
            if (zipBytes[i] == 0x50.toByte() && zipBytes[i + 1] == 0x4b.toByte() &&
                zipBytes[i + 2] == 0x01.toByte() && zipBytes[i + 3] == 0x02.toByte()
            ) {
                zipBytes[i + 24] = (newSize and 0xFF).toByte()
                zipBytes[i + 25] = ((newSize ushr 8) and 0xFF).toByte()
                zipBytes[i + 26] = ((newSize ushr 16) and 0xFF).toByte()
                zipBytes[i + 27] = ((newSize ushr 24) and 0xFF).toByte()
                return
            }
        }
        fail("Central directory header not found")
    }
}

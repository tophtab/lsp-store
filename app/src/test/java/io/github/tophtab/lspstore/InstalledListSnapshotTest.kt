package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstalledCatalog
import io.github.tophtab.lspstore.domain.model.InstalledCopies
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.RepositoryIndex
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.model.repoModuleFor
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.domain.model.sortedByLabel
import io.github.tophtab.lspstore.domain.usecase.InstalledListPreferences
import io.github.tophtab.lspstore.domain.usecase.InstalledListSnapshot
import io.github.tophtab.lspstore.domain.usecase.UpdateChecker
import io.github.tophtab.lspstore.domain.usecase.installedListSnapshots
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.ui.screens.installed.InstalledUiState
import io.github.tophtab.lspstore.ui.screens.installed.withSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InstalledListSnapshotTest {
    private fun snapshot(
        installed: List<InstalledModule>,
        modules: List<Module> = listOf(uiModule()),
        links: Map<String, String> = emptyMap(),
        preferences: InstalledListPreferences = InstalledListPreferences(),
    ): InstalledListSnapshot =
        InstalledListSnapshot.build(
            InstalledCatalog.build(RepositoryIndex.build(modules), InstalledCopies.build(installed, links), preferences.variantStates),
            preferences,
        )

    @Test
    fun directLinkedAndUnknownCopiesShareOneClassification() {
        val result =
            snapshot(
                listOf(uiInstalled(), uiInstalled("renamed", xposed = false), uiInstalled("unknown"), uiInstalled("ordinary", xposed = false)),
                listOf(uiModule(), uiModule("repo")),
                mapOf("renamed" to "repo"),
            )
        assertEquals(setOf("module", "repo"), result.updates.map { it.module.packageName }.toSet())
        assertEquals(listOf("unknown"), result.unknown.map { it.packageName })
        assertEquals(3, result.installedCount)
        assertEquals(mapOf("module" to "module", "renamed" to "repo"), result.repoPackageByInstalled)
        assertEquals(setOf("module", "renamed"), result.repoModulesByInstalled.keys)
    }

    @Test
    fun aConfirmedReplacementWinsAndUninstallFallsBackToTheNewestRemainingCopy() {
        val old = uiInstalled(code = 10)
        val replacement = uiInstalled("replacement", code = 1, xposed = false, updatedAt = 100)
        val module = uiModule().copy(latestRelease = ModuleVersion.parse("20-new"))
        val release = uiRelease("15-confirmed")
        val confirmed = ConfirmedInstallRecord(ResolvedInstallTarget.of(release, release.apkAssets.single()), "replacement", 1, "old", 100)
        val preferences = InstalledListPreferences(variantStates = mapOf("module" to ModuleVariantState(confirmedInstall = confirmed)))
        val links = mapOf("replacement" to "module")
        assertEquals(
            "replacement",
            snapshot(listOf(old, replacement), listOf(module), links, preferences)
                .updates
                .single()
                .installed.packageName,
        )
        assertEquals(
            "module",
            snapshot(listOf(old), listOf(module), links, preferences)
                .updates
                .single()
                .installed.packageName,
        )
    }

    @Test
    fun legacyVariantKeysUseTheSameCopyOnThePageAndInTheUpdateChecker() {
        val older = uiInstalled("renamed", code = 1, updatedAt = 100)
        val newer = uiInstalled(code = 8)
        val release = uiRelease("1-confirmed")
        val record = ConfirmedInstallRecord(ResolvedInstallTarget.of(release, release.apkAssets.single()), "renamed", 1, "old", 100)
        val preferences = InstalledListPreferences(variantStates = mapOf("renamed" to ModuleVariantState(confirmedInstall = record)))
        val modules = listOf(uiModule().copy(latestRelease = ModuleVersion.parse("9-new")))
        val links = mapOf("renamed" to "module")
        val result = snapshot(listOf(older, newer), modules, links, preferences)
        val updates = UpdateChecker.findUpdates(listOf(older, newer), modules, links = links, variantStates = preferences.variantStates)
        assertEquals(updates, result.updates)
        assertEquals("renamed", updates.single().installed.packageName)
        assertEquals(older, result.installedByRepo["module"])
        assertEquals(updates.map { it.installed.packageName }.toSet(), result.repoPackageByInstalled.keys)
    }

    @Test
    fun ignoredSkippedAndLegacyPreReleasePreferencesKeepTheirRules() {
        val module = uiModule().copy(latestBetaRelease = ModuleVersion.parse("3-beta"))
        val installed = listOf(uiInstalled("renamed"))
        val links = mapOf("renamed" to "module")
        val preferences = InstalledListPreferences(preReleases = setOf("renamed"))
        val result = snapshot(installed, listOf(module), links, preferences)
        assertEquals(
            "3-beta",
            result.updates
                .single()
                .latest.raw,
        )
        assertEquals(setOf("renamed", "module"), result.preReleases)
        for (key in listOf("renamed", "module")) {
            assertTrue(snapshot(installed, listOf(module), links, preferences.copy(ignoredUpdates = setOf(key))).updates.isEmpty())
            val skipped = preferences.copy(skipped = mapOf(key to SkippedVersion("3-beta")))
            assertTrue(snapshot(installed, listOf(module), links, skipped).updates.isEmpty())
        }
    }

    @Test
    fun pendingCopiesStayInUpdatesAndPendingEntriesKeepTheirCreationOrder() {
        val preferences =
            InstalledListPreferences(
                pending =
                    mapOf(
                        "module" to PendingInstall("module", createdAt = 10),
                        "other" to PendingInstall("other", createdAt = 20),
                    ),
            )
        val result = snapshot(listOf(uiInstalled()), preferences = preferences)
        assertEquals(listOf("module"), result.updates.map { it.module.packageName })
        assertEquals(listOf("other", "module"), result.pendingInstalls.map { it.packageName })
        assertTrue(result.upToDate.isEmpty())

        // Linked/aliased copies with a pending install also remain in updates until the new version lands.
        val linkedPreferences =
            InstalledListPreferences(
                pending = mapOf("installed.alias" to PendingInstall("installed.alias", repoPackageName = "module", createdAt = 30)),
            )
        val linked = snapshot(listOf(uiInstalled("installed.alias", code = 1)), links = mapOf("installed.alias" to "module"), preferences = linkedPreferences)
        assertEquals(listOf("module"), linked.updates.map { it.module.packageName })
        assertTrue(linked.upToDate.isEmpty())

        // Once PackageManager reports the new version, the module moves to upToDate.
        val updated = snapshot(listOf(uiInstalled("installed.alias", code = 2)), links = mapOf("installed.alias" to "module"), preferences = linkedPreferences)
        assertTrue(updated.updates.isEmpty())
        assertEquals(listOf("installed.alias"), updated.upToDate.map { it.packageName })
    }

    @Test
    fun sameCodeReuploadsAndAlphabeticalIdleOrderArePreserved() {
        val module = uiModule().copy(latestRelease = ModuleVersion.parse("1-reupload"), latestReleaseTime = "2023-11-15T00:00:00Z")
        val installed = uiInstalled(updatedAt = 1_700_000_000_000)
        assertEquals(1, snapshot(listOf(installed), listOf(module)).updates.size)
        val result = snapshot(listOf(uiInstalled("z", "Alpha", code = 2), uiInstalled("a", "alpha", code = 2)), listOf(uiModule("z"), uiModule("a")))
        assertEquals(listOf("a", "z"), result.upToDate.map { it.packageName })
    }

    @Test
    fun preparedIndexesTraverseRawInputsOnceAndAreReusedByEverySnapshot() {
        val modules = CountingList(List(400) { uiModule("repo$it").copy(latestRelease = ModuleVersion.parse("10-new")) })
        val installed = CountingList(List(1_200) { uiInstalled("copy$it", code = (it % 3 + 1).toLong()) })
        val links = (0 until 1_200).associate { "copy$it" to "repo${it / 3}" }
        val repository = RepositoryIndex.build(modules)
        val copies = InstalledCopies.build(installed, links)
        repeat(20) {
            val catalog = InstalledCatalog.build(repository, copies)
            assertEquals(400, UpdateChecker.findUpdates(catalog).size)
            assertEquals(400, InstalledListSnapshot.build(catalog, InstalledListPreferences()).installedCount)
            assertEquals("copy2", copies.forRepo("repo0")?.packageName)
        }
        assertEquals(400, modules.reads)
        assertEquals(1_200, installed.reads)
    }

    @Test
    fun streamingPartialRepositorySnapshotsSurfaceUpdatesOneByOne() =
        runTest {
            val dispatcher = QueuedDispatcher()
            val installed = listOf(uiInstalled("mod.a", code = 1), uiInstalled("mod.b", code = 1), uiInstalled("mod.c", code = 1))
            val cached =
                listOf(
                    uiModule("mod.a").copy(latestRelease = ModuleVersion.parse("1-1.0")),
                    uiModule("mod.b").copy(latestRelease = ModuleVersion.parse("1-1.0")),
                    uiModule("mod.c").copy(latestRelease = ModuleVersion.parse("1-1.0")),
                )
            val repository = MutableStateFlow(RepositoryIndex.build(cached))
            var uiState = InstalledUiState()
            backgroundScope.launch {
                installedListSnapshots(
                    repository,
                    MutableStateFlow(InstalledCopies.build(installed, emptyMap())),
                    MutableStateFlow(InstalledListPreferences()),
                    dispatcher,
                ).collect { uiState = uiState.withSnapshot(it) }
            }
            runCurrent()
            dispatcher.runAll()
            runCurrent()
            assertTrue(uiState.updates.isEmpty())
            assertEquals(listOf("mod.a", "mod.b", "mod.c"), uiState.upToDate.map { it.packageName })

            // Page 1 updates mod.b; it moves into updates while un-refreshed modules stay up-to-date.
            val afterPage1 =
                listOf(
                    uiModule("mod.b").copy(latestRelease = ModuleVersion.parse("2-2.0")),
                    cached[0],
                    cached[2],
                )
            repository.value = RepositoryIndex.build(afterPage1)
            runCurrent()
            dispatcher.runAll()
            runCurrent()
            assertEquals(listOf("mod.b"), uiState.updates.map { it.module.packageName })
            assertEquals(listOf("mod.a", "mod.c"), uiState.upToDate.map { it.packageName })
            assertTrue(uiState.unknown.isEmpty())

            // Later page updates mod.a with a higher versionCode; it appends after mod.b instead of jumping ahead.
            val afterPage2 =
                listOf(
                    uiModule("mod.a").copy(latestRelease = ModuleVersion.parse("5-5.0")),
                    afterPage1[0],
                    cached[2],
                )
            repository.value = RepositoryIndex.build(afterPage2)
            runCurrent()
            dispatcher.runAll()
            runCurrent()
            assertEquals(listOf("mod.b", "mod.a"), uiState.updates.map { it.module.packageName })
            assertEquals(listOf("mod.c"), uiState.upToDate.map { it.packageName })

            // A third update appends at the tail, and refreshing an existing update keeps its position with fresh version info.
            val afterPage3 =
                listOf(
                    uiModule("mod.b").copy(latestRelease = ModuleVersion.parse("3-3.0")),
                    afterPage2[0],
                    uiModule("mod.c").copy(latestRelease = ModuleVersion.parse("9-9.0")),
                )
            repository.value = RepositoryIndex.build(afterPage3)
            runCurrent()
            dispatcher.runAll()
            runCurrent()
            assertEquals(listOf("mod.b", "mod.a", "mod.c"), uiState.updates.map { it.module.packageName })
            assertEquals(
                "3-3.0",
                uiState.updates
                    .first()
                    .latest.raw,
            )
        }

    @Test
    fun aQueuedObsoleteCalculationCannotPublishAfterPreferencesChange() =
        runTest {
            val dispatcher = QueuedDispatcher()
            val preferences = MutableStateFlow(InstalledListPreferences())
            val results = mutableListOf<InstalledListSnapshot>()
            backgroundScope.launch {
                installedListSnapshots(
                    MutableStateFlow(RepositoryIndex.build(listOf(uiModule()))),
                    MutableStateFlow(InstalledCopies.build(listOf(uiInstalled()), emptyMap())),
                    preferences,
                    dispatcher,
                ).collect { results += it }
            }
            runCurrent()
            preferences.value = InstalledListPreferences(ignoredUpdates = setOf("module"))
            runCurrent()
            repeat(3) {
                dispatcher.runAll()
                runCurrent()
            }
            assertEquals(1, results.size)
            assertTrue(results.single().updates.isEmpty())
            assertEquals(setOf("module"), results.single().ignoredUpdates)
        }

    @Test
    fun dropsStaleNonXposedConfirmedInstall() {
        val ordinary = uiInstalled("com.ordinary.app", code = 20, xposed = false, updatedAt = 2_000L)
        val stale =
            ConfirmedInstallRecord(
                target = ResolvedInstallTarget("10-1.0", ModuleVersion.parse("10-1.0"), null, uiAsset("a.apk"), VariantSignature()),
                packageName = "com.ordinary.app",
                versionCode = 10L,
                versionName = "1.0",
                lastUpdateTime = 1_000L,
            )
        val catalog =
            InstalledCatalog.build(
                repository = RepositoryIndex.build(listOf(uiModule("com.repo.mod"))),
                copies = InstalledCopies.build(listOf(ordinary), emptyMap()),
                variantStates =
                    mapOf(
                        "com.repo.mod" to
                            ModuleVariantState(
                                status = ModuleVariantState.Status.TRUSTED,
                                signature = VariantSignature(packageName = "com.ordinary.app"),
                                confirmedInstall = stale,
                            ),
                    ),
            )
        assertTrue(catalog.modules.isEmpty())

        // A non-Xposed unlinked package sharing the repo package name must not hide a linked Xposed module.
        val nonXposedDirect = uiInstalled("com.repo.mod", code = 100, xposed = false)
        val linkedXposed = uiInstalled("com.repo.mod.xposed", code = 50, xposed = true)
        val linkedCatalog =
            InstalledCatalog.build(
                repository = RepositoryIndex.build(listOf(uiModule("com.repo.mod"))),
                copies =
                    InstalledCopies.build(
                        listOf(nonXposedDirect, linkedXposed),
                        mapOf("com.repo.mod.xposed" to "com.repo.mod"),
                    ),
            )
        assertEquals(listOf("com.repo.mod.xposed"), linkedCatalog.modules.map { it.packageName })
    }

    @Test
    fun sortedByLabelAndRepoLinkHelpers() {
        val sorted =
            listOf(
                uiInstalled("p.zeta", label = "zeta"),
                uiInstalled("p.alpha", label = "Alpha"),
                uiInstalled("p.b", label = "same"),
                uiInstalled("p.a", label = "Same"),
            ).sortedByLabel()
        assertEquals(listOf("p.alpha", "p.a", "p.b", "p.zeta"), sorted.map { it.packageName })

        val byPkg = listOf(uiModule("dev.example.direct"), uiModule("dev.example.repo")).associateBy { it.packageName }
        val links = mapOf("dev.example.renamed" to "dev.example.repo", "dev.example.gone" to "dev.example.removed")
        assertEquals("dev.example.direct", repoModuleFor("dev.example.direct", byPkg, emptyMap())?.packageName)
        assertEquals("dev.example.repo", repoModuleFor("dev.example.renamed", byPkg, links)?.packageName)
        assertNull(repoModuleFor("com.other.app", byPkg, emptyMap()))
        assertNull(repoModuleFor("dev.example.gone", byPkg, links))

        val installed =
            listOf(
                uiInstalled("dev.example.direct"),
                uiInstalled("dev.example.renamed"),
                uiInstalled("dev.example.gone"),
                uiInstalled("dev.example.repo", xposed = false),
                uiInstalled("com.other.app"),
            )
        assertEquals(setOf("dev.example.direct", "dev.example.repo"), repoPackagesOf(installed, byPkg, links))
    }
}

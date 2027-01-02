package io.github.tophtab.lspstore.ui.screens.installed

import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.searchTerms
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.BatchInstallState
import io.github.tophtab.lspstore.domain.usecase.InstalledListSnapshot
import io.github.tophtab.lspstore.domain.usecase.isActive
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.ScoredAsset

data class InstalledVariantPicker(
    val repoPackageName: String,
    val title: String,
    val selectedAssetName: String?,
    val candidates: List<ScoredAsset> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null,
    /** Set when the picker was opened by an update tap; picking continues that update. */
    val caller: UpdateInfo? = null,
    val release: Release? = null,
)

/** The repository module picker opened from an unknown installed row. */
data class InstalledLinkPicker(
    val installedPackage: String,
    val query: String = "",
    val results: List<Module> = emptyList(),
)

data class InstalledUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val updates: List<UpdateInfo> = emptyList(),
    val pendingInstalls: List<PendingInstall> = emptyList(),
    val upToDate: List<InstalledModule> = emptyList(),
    val unknown: List<InstalledModule> = emptyList(),
    val repoPackageByInstalled: Map<String, String> = emptyMap(),
    /** Repository entry behind each installed copy, so search can use its title, package and summary. */
    val repoModulesByInstalled: Map<String, Module> = emptyMap(),
    val installedCount: Int = 0,
    /** Mirrors the root switch: a silent uninstall asks for confirmation first. */
    val rootInstall: Boolean = false,
    /** Repository packages whose updates follow pre-releases too. */
    val preReleases: Set<String> = emptySet(),
    /** Repository packages that publish pre-releases at all (menu visibility). */
    val preReleaseCapable: Set<String> = emptySet(),
    val ignoredUpdates: Set<String> = emptySet(),
    val variantStates: Map<String, ModuleVariantState> = emptyMap(),
    val variantPicker: InstalledVariantPicker? = null,
    val linkPicker: InstalledLinkPicker? = null,
    /** Row states owned by the update run started on this screen. */
    val rowStates: Map<String, BatchInstallState> = emptyMap(),
    /** Installs started from a module page, mirrored so the row shows them too. */
    val detailRuns: Map<String, BatchInstallState> = emptyMap(),
    val batchRunning: Boolean = false,
    val batchTotal: Int = 0,
    val message: String? = null,
)

internal fun BatchInstallState.isBusy(): Boolean = phase.isActive || phase == BatchInstallPhase.PENDING_CONFIRMATION

internal fun InstalledUiState.pendingPackages(): Set<String> =
    buildSet(pendingInstalls.size * 2) {
        pendingInstalls.forEach { pending ->
            add(pending.packageName)
            pending.repoPackageName?.let(::add)
        }
    }

internal fun InstalledUiState.eligibleUpdates(visibleUpdates: List<UpdateInfo>): List<UpdateInfo> {
    val pending = pendingPackages()
    return visibleUpdates.filterNot { info ->
        info.module.packageName in detailRuns ||
            rowStates[info.module.packageName]?.isBusy() == true ||
            info.module.packageName in pending ||
            info.installed.packageName in pending
    }
}

/** Controllers retain byte counters; the page only observes structural changes. */
internal fun InstalledUiState.withoutProgress(): InstalledUiState =
    copy(
        rowStates = rowStates.mapValues { (_, state) -> state.copy(downloaded = 0, total = 0) },
        detailRuns = detailRuns.mapValues { (_, state) -> state.copy(downloaded = 0, total = 0) },
    )

internal fun InstalledUiState.withSnapshot(snapshot: InstalledListSnapshot): InstalledUiState =
    copy(
        updates = orderStreamedUpdates(updates, snapshot.updates),
        pendingInstalls = snapshot.pendingInstalls,
        upToDate = snapshot.upToDate,
        unknown = snapshot.unknown,
        repoPackageByInstalled = snapshot.repoPackageByInstalled,
        repoModulesByInstalled = snapshot.repoModulesByInstalled,
        installedCount = snapshot.installedCount,
        preReleases = snapshot.preReleases,
        preReleaseCapable = snapshot.preReleaseCapable,
        ignoredUpdates = snapshot.ignoredUpdates,
        variantStates = snapshot.variantStates,
    )

/**
 * Keeps already-visible updates in their existing positions and appends newly
 * discovered updates at the tail so streamed arrivals never jump ahead of items
 * already on screen.
 */
private fun orderStreamedUpdates(
    previous: List<UpdateInfo>,
    incoming: List<UpdateInfo>,
): List<UpdateInfo> {
    if (previous.isEmpty() || incoming.size <= 1) return incoming
    val byPackage = incoming.associateBy { it.module.packageName }
    val seen = HashSet<String>(incoming.size)
    val ordered = ArrayList<UpdateInfo>(incoming.size)
    for (item in previous) {
        val updated = byPackage[item.module.packageName] ?: continue
        if (seen.add(updated.module.packageName)) ordered += updated
    }
    for (item in incoming) {
        if (seen.add(item.module.packageName)) ordered += item
    }
    return ordered
}

/**
 * One rule for every installed-page row: a term matches the repository entry's
 * title, package or summary, or the installed copy's label, package or
 * description. Terms may draw from either side, so `english 小黑盒` can combine
 * the installed label with the repository title. When a link renamed the
 * package, both package names are searched.
 */
private fun installedRowMatches(
    terms: List<String>,
    repository: Module?,
    installed: InstalledModule,
): Boolean =
    terms.isNotEmpty() &&
        terms.all { term ->
            repository?.title?.contains(term, ignoreCase = true) == true ||
                repository?.packageName?.contains(term, ignoreCase = true) == true ||
                repository?.summary?.contains(term, ignoreCase = true) == true ||
                installed.label.contains(term, ignoreCase = true) ||
                installed.packageName.contains(term, ignoreCase = true) ||
                installed.description?.contains(term, ignoreCase = true) == true
        }

/** Installed rows use [installedRowMatches] with the repository entry they link to, if any. */
internal fun List<InstalledModule>.matching(
    query: String,
    repository: Map<String, Module> = emptyMap(),
): List<InstalledModule> {
    val terms = searchTerms(query)
    return if (terms.isEmpty()) {
        this
    } else {
        filter { module ->
            installedRowMatches(terms, repository[module.packageName], module)
        }
    }
}

/**
 * Update rows use the same [installedRowMatches] rule as every other installed
 * row. [completed] rows stay hidden even when they match.
 */
internal fun List<UpdateInfo>.matching(
    query: String,
    completed: Set<String>,
): List<UpdateInfo> {
    val terms = searchTerms(query)
    return filter { info ->
        info.module.packageName !in completed &&
            (terms.isEmpty() || installedRowMatches(terms, info.module, info.installed))
    }
}

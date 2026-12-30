package io.github.tophtab.lspstore.domain.model

import kotlinx.serialization.Serializable
import java.time.Instant

/** Where the Explore browse tab appears in top-level navigation. */
@Serializable
enum class ExploreMode {
    OFF,
    REPLACE_REPO,
    ADD_TAB,
}

/** Cooldown duration rules for hiding recently viewed modules in Explore. */
object ExploreCooldown {
    const val DEFAULT_DAYS = 7
    const val MIN_DAYS = 1
    const val MAX_DAYS = 365
    const val DAY_MILLIS = 86_400_000L

    /** Preset day options shown in Settings. */
    val OPTIONS: List<Int> = listOf(3, 7, 14, 30)

    fun normalize(days: Int): Int = days.coerceIn(MIN_DAYS, MAX_DAYS)

    fun cooldownMillis(days: Int): Long = normalize(days).toLong() * DAY_MILLIS
}

/**
 * Local frozen ordering of the Explore pool together with each shelf's last
 * scroll anchor. Keeping the pool frozen prevents newly updated modules from
 * pushing down the list between sessions.
 */
data class ExploreSnapshot(
    val packages: List<String> = emptyList(),
    val recentAnchorPackage: String? = null,
    val starredAnchorPackage: String? = null,
)

/** Resolved Explore shelves sharing one frozen pool of modules. */
data class ExploreShelves(
    val recentlyUpdated: List<Module> = emptyList(),
    val mostStarred: List<Module> = emptyList(),
)

/**
 * Pure filtering, snapshot ordering and anchor restoration for Explore.
 *
 * Explore is intentionally isolated from the main repository catalog: opening a
 * module puts it on a local cooldown here without ever hiding it from the
 * repository shelves or search.
 */
object ExploreDeck {
    fun isCoolingDown(
        seenAtMillis: Long?,
        nowMillis: Long,
        cooldownDays: Int,
    ): Boolean {
        if (seenAtMillis == null || seenAtMillis <= 0L) return false
        return nowMillis - seenAtMillis < ExploreCooldown.cooldownMillis(cooldownDays)
    }

    fun isEligible(
        module: Module,
        hidden: HiddenModules,
        installedPackages: Set<String>,
        favouritePackages: Set<String>,
        seenAtMillis: Map<String, Long>,
        cooldownDays: Int,
        nowMillis: Long,
    ): Boolean =
        !hidden.hides(module) &&
            module.packageName !in installedPackages &&
            module.packageName !in favouritePackages &&
            !isCoolingDown(seenAtMillis[module.packageName], nowMillis, cooldownDays)

    /** Builds a fresh snapshot order sorted by most recently published release. */
    fun buildFresh(
        index: List<Module>,
        hidden: HiddenModules,
        installedPackages: Set<String>,
        favouritePackages: Set<String>,
        seenAtMillis: Map<String, Long>,
        cooldownDays: Int,
        nowMillis: Long,
    ): List<Module> =
        index
            .filter { module ->
                isEligible(
                    module = module,
                    hidden = hidden,
                    installedPackages = installedPackages,
                    favouritePackages = favouritePackages,
                    seenAtMillis = seenAtMillis,
                    cooldownDays = cooldownDays,
                    nowMillis = nowMillis,
                )
            }.sortedWith(
                compareByDescending<Module> { it.lastPublishedAt ?: Instant.EPOCH }
                    .thenBy { it.title },
            )

    /** Builds both shelves from a single resolved module list. */
    fun shelvesFrom(recentlyUpdated: List<Module>): ExploreShelves =
        ExploreShelves(
            recentlyUpdated = recentlyUpdated,
            mostStarred =
                recentlyUpdated.sortedWith(
                    compareByDescending<Module> { it.stars }.thenBy { it.title },
                ),
        )

    /**
     * Resolves both Explore shelves from [snapshotPackages] using live metadata
     * from [index]. Modules kept for the active session stay in place via
     * [sessionKeptPackages] (unless explicitly ignored) so returning from a
     * detail screen never shifts the viewport.
     */
    fun resolveSnapshot(
        index: List<Module>,
        snapshotPackages: List<String>,
        hidden: HiddenModules,
        installedPackages: Set<String>,
        favouritePackages: Set<String>,
        seenAtMillis: Map<String, Long>,
        sessionKeptPackages: Set<String> = emptySet(),
        cooldownDays: Int,
        nowMillis: Long,
        byPackage: Map<String, Module>? = null,
    ): ExploreShelves {
        val lookup = byPackage ?: index.associateBy { it.packageName }
        val recentlyUpdated =
            buildList {
                for (pkg in snapshotPackages) {
                    val module = lookup[pkg] ?: continue
                    if (hidden.hides(module)) continue
                    val keepForSession = pkg in sessionKeptPackages
                    if (
                        keepForSession ||
                        (
                            pkg !in installedPackages &&
                                pkg !in favouritePackages &&
                                !isCoolingDown(seenAtMillis[pkg], nowMillis, cooldownDays)
                        )
                    ) {
                        add(module)
                    }
                }
            }
        return shelvesFrom(recentlyUpdated)
    }

    /**
     * Restores the scroll index for [anchorPackage]. If the anchor itself was
     * filtered out since the last visit (for example, opened and put on cooldown),
     * lands on the next surviving module after it in [orderedPackages], falling
     * back to the nearest surviving module before it when at the end.
     */
    fun resolveAnchorIndex(
        orderedPackages: List<String>,
        displayedPackages: List<String>,
        anchorPackage: String?,
    ): Int {
        if (anchorPackage.isNullOrBlank() || displayedPackages.isEmpty()) return 0
        val exact = displayedPackages.indexOf(anchorPackage)
        if (exact >= 0) return exact

        val referenceIndex = orderedPackages.indexOf(anchorPackage)
        if (referenceIndex < 0) return 0

        val displayedIndexByPackage = HashMap<String, Int>(displayedPackages.size)
        displayedPackages.forEachIndexed { index, pkg -> displayedIndexByPackage[pkg] = index }

        for (i in (referenceIndex + 1) until orderedPackages.size) {
            displayedIndexByPackage[orderedPackages[i]]?.let { return it }
        }
        for (i in (referenceIndex - 1) downTo 0) {
            displayedIndexByPackage[orderedPackages[i]]?.let { return it }
        }
        return 0
    }

    /** Drops entries older than the maximum supported cooldown so storage stays bounded. */
    fun pruneExpired(
        seenAtMillis: Map<String, Long>,
        nowMillis: Long,
    ): Map<String, Long> {
        val retentionMillis = ExploreCooldown.cooldownMillis(ExploreCooldown.MAX_DAYS)
        return seenAtMillis.filterValues { ts ->
            ts > 0L && nowMillis - ts < retentionMillis
        }
    }
}

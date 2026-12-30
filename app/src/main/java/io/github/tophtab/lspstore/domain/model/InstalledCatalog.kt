package io.github.tophtab.lspstore.domain.model

import io.github.tophtab.lspstore.domain.variant.ModuleVariantState

/** Repository metadata that only needs rebuilding when the catalog changes. */
class RepositoryIndex private constructor(
    val byPackage: Map<String, Module>,
    val preReleaseCapable: Set<String>,
) {
    companion object {
        fun build(modules: List<Module>): RepositoryIndex {
            val byPackage = mutableMapOf<String, Module>()
            val preReleaseCapable = mutableSetOf<String>()
            modules.forEach { module ->
                byPackage[module.packageName] = module
                if (module.hasPreReleases) preReleaseCapable += module.packageName
            }
            return RepositoryIndex(byPackage, preReleaseCapable)
        }
    }
}

/** Groups direct and renamed copies once, including non-module replacement APKs. */
class InstalledCopies private constructor(
    val modules: List<InstalledModule>,
    val byPackage: Map<String, InstalledModule>,
    val links: Map<String, String>,
    private val newestByRepo: Map<String, InstalledModule>,
) {
    fun forRepo(
        repoPackage: String,
        preferredPackage: String? = null,
    ): InstalledModule? =
        byPackage[preferredPackage]?.takeIf {
            it.packageName == repoPackage || links[it.packageName] == repoPackage
        } ?: newestByRepo[repoPackage]

    companion object {
        fun build(
            installed: List<InstalledModule>,
            links: Map<String, String>,
        ): InstalledCopies {
            val modules = ArrayList<InstalledModule>(installed.size)
            val byPackage = mutableMapOf<String, InstalledModule>()
            val newest = mutableMapOf<String, InstalledModule>()

            fun add(
                repo: String,
                module: InstalledModule,
            ) {
                val previous = newest[repo]
                if (previous == null || INSTALLED_COPY_ORDER.compare(module, previous) > 0) newest[repo] = module
            }
            installed.forEach { module ->
                modules += module
                byPackage[module.packageName] = module
                add(module.packageName, module)
                links[module.packageName]?.takeIf { it != module.packageName }?.let { add(it, module) }
            }
            return InstalledCopies(modules, byPackage, links, newest)
        }
    }
}

/** The same followed copies drive the installed page and every update check. */
class InstalledCatalog private constructor(
    val repository: RepositoryIndex,
    val copies: InstalledCopies,
    val modules: List<InstalledModule>,
    val repoByInstalled: Map<String, Module>,
    private val statesByRepo: Map<String, ModuleVariantState>,
) {
    fun variantState(module: Module): ModuleVariantState? = statesByRepo[module.packageName]

    companion object {
        fun build(
            repository: RepositoryIndex,
            copies: InstalledCopies,
            variantStates: Map<String, ModuleVariantState> = emptyMap(),
        ): InstalledCatalog {
            val chosenPackages =
                variantStates.values
                    .mapNotNull { state ->
                        val confirmed = state.confirmedInstall
                        if (confirmed != null) {
                            confirmed.packageName.takeIf { confirmed.matches(copies.byPackage[it]) }
                        } else {
                            state.signature?.packageName
                        }
                    }.toSet()
            val statesByRepo = mutableMapOf<String, ModuleVariantState>()
            variantStates.forEach { (key, state) ->
                val repo = repoModuleFor(key, repository.byPackage, copies.links)?.packageName ?: return@forEach
                // Canonical entries win. Multiple legacy aliases follow the newest
                // recorded preference, so one repository still has one visible row.
                val previous = statesByRepo[repo]
                if (key == repo || (repo !in variantStates && (previous == null || state.updatedAt > previous.updatedAt))) {
                    statesByRepo[repo] = state
                }
            }
            val eligible =
                copies.modules.filter {
                    it.isXposedModule || it.packageName in copies.links || it.packageName in chosenPackages
                }
            val eligibleByPackage = eligible.associateBy { it.packageName }
            val newestEligibleByRepo = mutableMapOf<String, InstalledModule>()
            eligible.forEach { installed ->
                val repo =
                    repoModuleFor(installed.packageName, repository.byPackage, copies.links)?.packageName
                        ?: return@forEach
                val previous = newestEligibleByRepo[repo]
                if (previous == null || INSTALLED_COPY_ORDER.compare(installed, previous) > 0) {
                    newestEligibleByRepo[repo] = installed
                }
            }
            val modules = mutableListOf<InstalledModule>()
            val repoByInstalled = mutableMapOf<String, Module>()
            eligible.forEach { installed ->
                val module = repoModuleFor(installed.packageName, repository.byPackage, copies.links)
                if (module != null) {
                    val preferred = statesByRepo[module.packageName]?.activePackage
                    val winner =
                        eligibleByPackage[preferred]?.takeIf {
                            it.packageName == module.packageName || copies.links[it.packageName] == module.packageName
                        } ?: newestEligibleByRepo[module.packageName]
                    if (winner?.packageName != installed.packageName) return@forEach
                    repoByInstalled[installed.packageName] = module
                }
                modules += installed
            }
            return InstalledCatalog(repository, copies, modules, repoByInstalled, statesByRepo)
        }
    }
}

/** The package an APK is expected to replace: installed copy when present, else repository listing. */
fun expectedPackage(
    installedPackage: String?,
    repoPackage: String,
): String = installedPackage?.takeIf { it.isNotBlank() } ?: repoPackage

internal val INSTALLED_COPY_ORDER: Comparator<InstalledModule> =
    compareBy<InstalledModule> { it.versionCode }
        .thenBy { it.lastUpdateTime }
        .thenBy { it.packageName }

/** Follow the user's confirmed package, or the newest known copy for legacy data. */
fun installedCopyForRepo(
    repoPackage: String,
    installed: List<InstalledModule>,
    links: Map<String, String>,
    preferredPackage: String? = null,
): InstalledModule? {
    val candidates =
        installed.filter {
            it.packageName == repoPackage || links[it.packageName] == repoPackage
        }
    return candidates.firstOrNull { it.packageName == preferredPackage }
        ?: candidates.maxWithOrNull(INSTALLED_COPY_ORDER)
}

/** Repository package names are canonical; legacy entries keyed by installed package are still honoured. */
fun Set<String>.tracksPreReleases(
    installedPackage: String?,
    repoPackage: String,
): Boolean = repoPackage in this || (!installedPackage.isNullOrBlank() && installedPackage in this)

/** Repository entry an installed package belongs to (direct match or manual link). */
fun repoModuleFor(
    installedPackage: String,
    byPackage: Map<String, Module>,
    links: Map<String, String>,
): Module? = byPackage[installedPackage] ?: links[installedPackage]?.let(byPackage::get)

/** Repository package names of installed Xposed modules present in [byPackage]. */
fun repoPackagesOf(
    installed: List<InstalledModule>,
    byPackage: Map<String, Module>,
    links: Map<String, String>,
): Set<String> =
    installed
        .asSequence()
        .filter { it.isXposedModule }
        .mapNotNull { repoModuleFor(it.packageName, byPackage, links)?.packageName }
        .toSet()

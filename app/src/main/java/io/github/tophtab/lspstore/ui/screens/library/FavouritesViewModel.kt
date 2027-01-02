package io.github.tophtab.lspstore.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledCopies
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.SingleLoadRunner
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FavouritesUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val modules: List<Module> = emptyList(),
    val installedCopies: Map<String, InstalledModule> = emptyMap(),
)

internal fun buildFavouriteModules(
    favouriteNames: List<String>,
    byPackage: Map<String, Module>,
    hidden: HiddenModules,
): List<Module> =
    favouriteNames
        .mapNotNull { name -> byPackage[name] }
        .filterNot(hidden::hides)

internal fun resolveFavouriteInstalledCopies(
    favouriteNames: List<String>,
    byPackage: Map<String, Module>,
    installed: List<InstalledModule>,
    links: Map<String, String>,
): Map<String, InstalledModule> {
    if (favouriteNames.isEmpty() || byPackage.isEmpty() || installed.isEmpty()) return emptyMap()
    val copies = InstalledCopies.build(installed, links)
    return buildMap(favouriteNames.size) {
        favouriteNames.forEach { repo ->
            if (repo in byPackage) {
                copies.forRepo(repo)?.let { put(repo, it) }
            }
        }
    }
}

internal suspend fun loadFavouritesCatalog(
    computeDispatcher: CoroutineDispatcher,
    fetchIndex: suspend () -> List<Module>,
    fetchInstalled: suspend () -> List<InstalledModule>,
): Triple<List<Module>, Map<String, Module>, List<InstalledModule>> {
    val (modules, rawInstalled) =
        coroutineScope {
            val modulesDeferred = async { fetchIndex() }
            val installedDeferred = async { fetchInstalled() }
            modulesDeferred.await() to installedDeferred.await()
        }
    return withContext(computeDispatcher) {
        Triple(
            modules,
            modules.associateBy { it.packageName },
            rawInstalled.filter { it.isXposedModule },
        )
    }
}

class FavouritesViewModel(
    private val container: AppContainer,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val installedRepository = container.installedRepository
    private val libraryRepository = container.libraryRepository
    private val installer = container.installer

    private val _state = MutableStateFlow(FavouritesUiState())
    val state = _state.asStateFlow()

    private var index: List<Module> = emptyList()
    private var byPackage: Map<String, Module> = emptyMap()
    private var names: List<String> = emptyList()
    private var installedRaw: List<InstalledModule> = emptyList()
    private var links: Map<String, String> = emptyMap()
    private var hidden: HiddenModules = HiddenModules()
    private var rebuildJob: Job? = null
    private var badgesJob: Job? = null
    private val loader = SingleLoadRunner(viewModelScope)

    init {
        viewModelScope.launch {
            libraryRepository.favourites.collect {
                names = it
                rebuild()
                refreshInstalledBadges()
            }
        }
        viewModelScope.launch {
            libraryRepository.links.collect { value ->
                links = value
                refreshInstalledBadges()
            }
        }
        viewModelScope.launch {
            // An ignored module stays in the stored list so ignoring is
            // reversible, but it is not shown on any browsing screen. Keyword
            // matches hide the same way.
            libraryRepository.hiddenModules.collect { value ->
                hidden = value
                rebuild()
            }
        }

        suspend fun reloadInstalled() {
            val installed =
                runCatchingCancellable {
                    installedRepository.getInstalledModules(force = true).filter { it.isXposedModule }
                }.getOrNull() ?: return
            installedRaw = installed
            refreshInstalledBadges()
        }
        viewModelScope.launch { installer.installedPackages.collect { reloadInstalled() } }
        viewModelScope.launch { installer.packageChanges.collect { reloadInstalled() } }
        load()
    }

    fun remove(packageName: String) {
        viewModelScope.launch { libraryRepository.toggleFavourite(packageName) }
    }

    fun refresh() = load()

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = index.isEmpty(), error = null) } },
            load = {
                loadFavouritesCatalog(
                    computeDispatcher = computeDispatcher,
                    fetchIndex = { moduleRepository.getIndex(force = false) },
                    fetchInstalled = { installedRepository.getInstalledModules() },
                )
            },
            onSuccess = { (modules, mapped, installed) ->
                index = modules
                byPackage = mapped
                installedRaw = installed
                _state.update { it.copy(isLoading = false) }
                refreshInstalledBadges()
                rebuild()
            },
            onFailure = { error ->
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = error.toUserMessage(container.appContext, R.string.library_load_failed),
                    )
                }
            },
        )
    }

    private fun rebuild() {
        val currentNames = names
        val currentByPackage = byPackage
        val currentHidden = hidden
        rebuildJob?.cancel()
        rebuildJob =
            viewModelScope.launch {
                val visible =
                    withContext(computeDispatcher) {
                        buildFavouriteModules(currentNames, currentByPackage, currentHidden)
                    }
                if (names != currentNames || byPackage !== currentByPackage || hidden != currentHidden) return@launch
                _state.update { it.copy(modules = visible) }
            }
    }

    private fun refreshInstalledBadges() {
        val currentNames = names
        val currentByPackage = byPackage
        val currentInstalled = installedRaw
        val currentLinks = links
        badgesJob?.cancel()
        badgesJob =
            viewModelScope.launch {
                val resolved =
                    withContext(computeDispatcher) {
                        resolveFavouriteInstalledCopies(currentNames, currentByPackage, currentInstalled, currentLinks)
                    }
                if (
                    names != currentNames ||
                    byPackage !== currentByPackage ||
                    installedRaw !== currentInstalled ||
                    links != currentLinks
                ) {
                    return@launch
                }
                _state.update { it.copy(installedCopies = resolved) }
            }
    }
}

package io.github.tophtab.lspstore.ui.screens.author

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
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
import java.time.Instant

data class AuthorUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val author: String = "",
    val modules: List<Module> = emptyList(),
    val installedPackages: Set<String> = emptySet(),
)

internal fun buildAuthorShelf(
    modules: List<Module>,
    author: String,
): List<Module> =
    modules
        .filter { it.contributor.equals(author, ignoreCase = true) }
        .sortedByDescending { it.lastPublishedAt ?: Instant.EPOCH }

internal data class LoadedAuthorCatalog(
    val modules: List<Module>,
    val byPackage: Map<String, Module>,
    val authorShelf: List<Module>,
    val installed: List<InstalledModule>,
)

internal suspend fun loadAuthorCatalog(
    author: String,
    computeDispatcher: CoroutineDispatcher,
    fetchIndex: suspend () -> List<Module>,
    fetchInstalled: suspend () -> List<InstalledModule>,
): LoadedAuthorCatalog {
    val (modules, installed) =
        coroutineScope {
            val modulesDeferred = async { fetchIndex() }
            val installedDeferred = async { fetchInstalled() }
            modulesDeferred.await() to installedDeferred.await()
        }
    return withContext(computeDispatcher) {
        LoadedAuthorCatalog(
            modules = modules,
            byPackage = modules.associateBy { it.packageName },
            authorShelf = buildAuthorShelf(modules, author),
            installed = installed,
        )
    }
}

class AuthorViewModel(
    private val container: AppContainer,
    private val author: String,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val installedRepository = container.installedRepository
    private val libraryRepository = container.libraryRepository

    private val _state = MutableStateFlow(AuthorUiState(author = author))
    val state = _state.asStateFlow()

    private var index: List<Module> = emptyList()
    private var byPackage: Map<String, Module> = emptyMap()
    private var authorShelf: List<Module> = emptyList()
    private var installedRaw: List<InstalledModule> = emptyList()
    private var links: Map<String, String> = emptyMap()
    private var hidden: HiddenModules = HiddenModules()
    private var shelfJob: Job? = null
    private var installedJob: Job? = null
    private val loader = SingleLoadRunner(viewModelScope)

    init {
        viewModelScope.launch {
            libraryRepository.hiddenModules.collect { value ->
                hidden = value
                applyHidden()
            }
        }
        viewModelScope.launch {
            libraryRepository.links.collect { value ->
                links = value
                refreshInstalledPackages()
            }
        }
        load()
    }

    fun refresh() = load()

    /**
     * Hides [packageName] from this author's shelf. The ignored-modules stream
     * collected in `init` re-applies the cached shelf, so the card disappears as
     * soon as the preference write lands.
     */
    fun ignoreModule(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = true) }
    }

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = index.isEmpty(), error = null) } },
            load = {
                loadAuthorCatalog(
                    author = author,
                    computeDispatcher = computeDispatcher,
                    fetchIndex = { moduleRepository.getIndex(force = false) },
                    fetchInstalled = { installedRepository.getInstalledModules() },
                )
            },
            onSuccess = { loaded ->
                index = loaded.modules
                byPackage = loaded.byPackage
                authorShelf = loaded.authorShelf
                installedRaw = loaded.installed
                _state.update { it.copy(isLoading = false) }
                applyHidden()
                refreshInstalledPackages()
            },
            onFailure = { error ->
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = error.toUserMessage(container.appContext, R.string.author_load_failed),
                    )
                }
            },
        )
    }

    /** The author's cached shelf, minus modules the user chose to ignore. */
    private fun applyHidden() {
        val currentShelf = authorShelf
        val currentHidden = hidden
        shelfJob?.cancel()
        shelfJob =
            viewModelScope.launch {
                val visible = withContext(computeDispatcher) { currentShelf.filterNot(currentHidden::hides) }
                if (authorShelf !== currentShelf || hidden != currentHidden) return@launch
                _state.update { it.copy(modules = visible) }
            }
    }

    private fun refreshInstalledPackages() {
        val currentInstalled = installedRaw
        val currentByPackage = byPackage
        val currentLinks = links
        installedJob?.cancel()
        installedJob =
            viewModelScope.launch {
                val installedPackages =
                    withContext(computeDispatcher) {
                        repoPackagesOf(currentInstalled, currentByPackage, currentLinks)
                    }
                if (
                    installedRaw !== currentInstalled ||
                    byPackage !== currentByPackage ||
                    links != currentLinks
                ) {
                    return@launch
                }
                _state.update { it.copy(installedPackages = installedPackages) }
            }
    }
}

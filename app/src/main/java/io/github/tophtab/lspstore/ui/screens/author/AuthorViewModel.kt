package io.github.tophtab.lspstore.ui.screens.author

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.repoPackagesOf
import io.github.tophtab.lspstore.ui.SingleLoadRunner
import io.github.tophtab.lspstore.ui.toUserMessage
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AuthorUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val author: String = "",
    val modules: List<Module> = emptyList(),
    val installedPackages: Set<String> = emptySet(),
)

class AuthorViewModel internal constructor(
    private val moduleRepository: ModuleRepository,
    private val installedRepository: InstalledModulesRepository,
    private val libraryRepository: LibraryRepository,
    private val author: String,
    private val errorMessage: (Throwable) -> String,
) : ViewModel() {

    constructor(container: AppContainer, author: String) : this(
        moduleRepository = container.moduleRepository,
        installedRepository = container.installedRepository,
        libraryRepository = container.libraryRepository,
        author = author,
        errorMessage = { it.toUserMessage(container.appContext, R.string.author_load_failed) },
    )

    private val _state = MutableStateFlow(AuthorUiState(author = author))
    val state = _state.asStateFlow()

    private var index: List<Module> = emptyList()
    private var byPackage: Map<String, Module> = emptyMap()
    private var installedRaw: List<InstalledModule> = emptyList()
    private var links: Map<String, String> = emptyMap()
    private var hidden: HiddenModules = HiddenModules()
    private val loader = SingleLoadRunner(viewModelScope)

    init {
        viewModelScope.launch {
            libraryRepository.hiddenModules.collect { value ->
                hidden = value
                applyIndex()
            }
        }
        viewModelScope.launch {
            libraryRepository.links.collect { value ->
                links = value
                applyIndex()
            }
        }
        load()
    }

    fun refresh() = load()

    /**
     * Hides [packageName] from this author's shelf. The ignored-modules stream
     * collected in `init` re-applies the index, so the card disappears as soon
     * as the preference write lands.
     */
    fun ignoreModule(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = true) }
    }

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = index.isEmpty(), error = null) } },
            load = {
                moduleRepository.getIndex(force = false) to installedRepository.getInstalledModules()
            },
            onSuccess = { (modules, installed) ->
                index = modules
                byPackage = modules.associateBy { it.packageName }
                installedRaw = installed
                _state.update { it.copy(isLoading = false) }
                applyIndex()
            },
            onFailure = { error ->
                _state.update { it.copy(isLoading = false, error = errorMessage(error)) }
            },
        )
    }

    /** The author's shelf, minus modules the user chose to ignore. */
    private fun applyIndex() {
        val mine = index
            .filter { it.contributor.equals(author, ignoreCase = true) }
            .filterNot(hidden::hides)
            .sortedByDescending { it.lastPublishedAt ?: Instant.EPOCH }
        val installedPackages = repoPackagesOf(installedRaw, byPackage, links)
        _state.update {
            it.copy(modules = mine, installedPackages = installedPackages)
        }
    }

    companion object {
        fun factory(container: AppContainer, author: String) = viewModelFactory {
            initializer { AuthorViewModel(container, author) }
        }
    }
}

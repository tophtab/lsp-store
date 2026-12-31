package io.github.tophtab.lspstore.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.model.repoModuleFor
import io.github.tophtab.lspstore.domain.model.tracksPreReleases
import io.github.tophtab.lspstore.ui.SingleLoadRunner
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One row in the "Ignored updates" screen. A row is either a module whose update
 * checks were turned off, or one or more versions the user skipped.
 */
data class SkippedItem(
    val packageName: String,
    val title: String,
    val skippedVersion: String?,
    val latestVersion: String?,
    val ignoredNames: List<String>,
    val skippedNames: List<String>,
) {
    val isModuleIgnored: Boolean get() = ignoredNames.isNotEmpty()
}

data class SkippedUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val items: List<SkippedItem> = emptyList(),
)

private class SkippedItemBuilder(
    val packageName: String,
    val title: String,
    val latestVersion: String?,
) {
    val ignoredNames = mutableListOf<String>()
    val skippedNames = mutableListOf<String>()
    var skippedVersion: SkippedVersion? = null
}

private data class SkippedInputs(
    val byPackage: Map<String, Module>,
    val skipped: Map<String, SkippedVersion>,
    val ignored: Set<String>,
    val links: Map<String, String>,
    val preReleases: Set<String>,
)

internal fun buildSkippedItems(
    byPackage: Map<String, Module>,
    skipped: Map<String, SkippedVersion>,
    ignored: Set<String>,
    links: Map<String, String>,
    preReleases: Set<String>,
): List<SkippedItem> {
    val builders = LinkedHashMap<String, SkippedItemBuilder>()

    fun builderFor(name: String): SkippedItemBuilder {
        val module = repoModuleFor(name, byPackage, links)
        val key = module?.packageName ?: name
        return builders.getOrPut(key) {
            val includePreReleases =
                module
                    ?.let { preReleases.tracksPreReleases(name, it.packageName) }
                    ?: (name in preReleases)
            SkippedItemBuilder(
                packageName = key,
                title = module?.title ?: name,
                latestVersion =
                    module
                        ?.latestFor(includePreReleases)
                        ?.raw,
            )
        }
    }

    ignored.forEach { name ->
        builderFor(name).ignoredNames += name
    }
    skipped.forEach { (name, version) ->
        val builder = builderFor(name)
        builder.skippedNames += name
        val current = builder.skippedVersion?.versionCode ?: Long.MIN_VALUE
        val candidate = version.versionCode ?: Long.MIN_VALUE
        if (builder.skippedVersion == null || candidate > current) {
            builder.skippedVersion = version
        }
    }

    return builders.values
        .map { builder ->
            SkippedItem(
                packageName = builder.packageName,
                title = builder.title,
                skippedVersion = builder.skippedVersion?.versionName,
                latestVersion = displaySkippedVersion(builder.latestVersion),
                ignoredNames = builder.ignoredNames,
                skippedNames = builder.skippedNames,
            )
        }.sortedBy { it.title.lowercase() }
}

private fun displaySkippedVersion(raw: String?): String? = raw?.let { it.substringAfter('-', "").ifBlank { it } }

@OptIn(ExperimentalCoroutinesApi::class)
internal fun skippedItemsFlow(
    byPackage: Flow<Map<String, Module>>,
    skippedUpdates: Flow<Map<String, SkippedVersion>>,
    ignoredUpdates: Flow<Set<String>>,
    links: Flow<Map<String, String>>,
    preReleaseModules: Flow<Set<String>>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): Flow<List<SkippedItem>> =
    combine(byPackage, skippedUpdates, ignoredUpdates, links, preReleaseModules) {
        map,
        skipped,
        ignored,
        linkMap,
        preReleases,
        ->
        SkippedInputs(map, skipped, ignored, linkMap, preReleases)
    }.mapLatest { inputs ->
        withContext(dispatcher) {
            buildSkippedItems(
                byPackage = inputs.byPackage,
                skipped = inputs.skipped,
                ignored = inputs.ignored,
                links = inputs.links,
                preReleases = inputs.preReleases,
            )
        }
    }

class SkippedUpdatesViewModel(
    private val container: AppContainer,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val libraryRepository = container.libraryRepository

    private val _state = MutableStateFlow(SkippedUiState())
    val state = _state.asStateFlow()

    private val byPackage = MutableStateFlow<Map<String, Module>>(emptyMap())
    private val loader = SingleLoadRunner(viewModelScope)

    init {
        viewModelScope.launch {
            skippedItemsFlow(
                byPackage = byPackage,
                skippedUpdates = libraryRepository.skippedUpdates,
                ignoredUpdates = libraryRepository.ignoredUpdates,
                links = libraryRepository.links,
                preReleaseModules = libraryRepository.preReleaseModules,
                dispatcher = computeDispatcher,
            ).collect { items ->
                _state.update { it.copy(items = items) }
            }
        }
        load()
    }

    /**
     * Restores a row: turns update checks back on for an ignored module and
     * clears any versions skipped for it.
     */
    fun restore(item: SkippedItem) {
        viewModelScope.launch {
            item.ignoredNames.forEach { name ->
                libraryRepository.setUpdateCheckEnabled(name, enabled = true)
            }
            item.skippedNames.forEach { name ->
                libraryRepository.unskipUpdate(name)
            }
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            libraryRepository.clearSkippedUpdates()
            libraryRepository.clearIgnoredUpdates()
        }
    }

    fun refresh() = load()

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = byPackage.value.isEmpty(), error = null) } },
            load = {
                val modules = moduleRepository.getIndex(force = false)
                withContext(computeDispatcher) { modules.associateBy { it.packageName } }
            },
            onSuccess = { mapped ->
                byPackage.value = mapped
                _state.update { it.copy(isLoading = false) }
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
}

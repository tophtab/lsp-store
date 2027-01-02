package io.github.tophtab.lspstore.ui.screens.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.searchTerms
import io.github.tophtab.lspstore.ui.SingleLoadRunner
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One row in the "Ignored repository modules" screen. */
data class IgnoredModuleItem(
    val packageName: String,
    val title: String,
)

/** One keyword rule, with how many modules it currently matches. */
data class IgnoredKeywordItem(
    val keyword: String,
    /** Matches in the loaded index; null while the index is unavailable. */
    val matchCount: Int?,
)

data class IgnoredModulesUiState(
    val isLoading: Boolean = true,
    val error: String? = null,
    val items: List<IgnoredModuleItem> = emptyList(),
    val keywords: List<IgnoredKeywordItem> = emptyList(),
    val isAddingKeyword: Boolean = false,
    val keywordDraft: String = "",
    val keywordError: String? = null,
    /** Modules the draft would hide, so an over-broad keyword is visible before it is added. */
    val keywordMatchCount: Int? = null,
)

internal data class IgnoredModulesSnapshot(
    val items: List<IgnoredModuleItem>,
    val keywords: List<IgnoredKeywordItem>,
    val keywordMatchCount: Int?,
)

internal fun normalizeKeywordCacheKey(query: String): String = searchTerms(query).joinToString(" ")

internal fun countKeywordMatches(
    modules: List<Module>,
    query: String,
): Int {
    val terms = searchTerms(query)
    if (terms.isEmpty()) return 0
    return modules.count { it.matchesTerms(terms) }
}

internal fun buildIgnoredModulesSnapshot(
    modules: List<Module>?,
    byPackage: Map<String, Module>,
    ignored: Set<String>,
    keywords: List<String>,
    draft: String,
    cachedKeywordCounts: Map<String, Int> = emptyMap(),
): IgnoredModulesSnapshot {
    // The index supplies the display title; a module that left the
    // repository still has an entry, so the row falls back to its package
    // name and stays restorable.
    val items =
        ignored.map { name ->
            IgnoredModuleItem(
                packageName = name,
                title = byPackage[name]?.title ?: name,
            )
        }
    var computedCounts: MutableMap<String, Int>? = null

    fun resolveCount(
        list: List<Module>,
        query: String,
    ): Int {
        val key = normalizeKeywordCacheKey(query)
        cachedKeywordCounts[key]?.let { return it }
        computedCounts?.get(key)?.let { return it }
        val count = countKeywordMatches(list, query)
        val computed = computedCounts ?: mutableMapOf<String, Int>().also { computedCounts = it }
        computed[key] = count
        return count
    }
    val keywordItems =
        keywords.map { keyword ->
            IgnoredKeywordItem(
                keyword = keyword,
                matchCount = modules?.let { resolveCount(it, keyword) },
            )
        }
    val draftCount =
        if (modules == null || draft.trim().isEmpty()) {
            null
        } else {
            resolveCount(modules, draft)
        }
    return IgnoredModulesSnapshot(
        items = items,
        keywords = keywordItems,
        keywordMatchCount = draftCount,
    )
}

private fun validateKeywordDraft(
    context: Context,
    draft: String,
    keywords: List<String>,
): String? =
    when {
        draft.isEmpty() -> {
            context.getString(R.string.library_ignore_keyword_blank)
        }

        draft.length > HiddenModules.MAX_KEYWORD_LENGTH -> {
            context.resources.getQuantityString(
                R.plurals.library_ignore_keyword_too_long,
                HiddenModules.MAX_KEYWORD_LENGTH,
                HiddenModules.MAX_KEYWORD_LENGTH,
            )
        }

        keywords.any { it.equals(draft, ignoreCase = true) } -> {
            context.getString(R.string.library_ignore_keyword_duplicate)
        }

        keywords.size >= HiddenModules.MAX_KEYWORDS -> {
            context.resources.getQuantityString(
                R.plurals.library_ignore_keyword_limit,
                HiddenModules.MAX_KEYWORDS,
                HiddenModules.MAX_KEYWORDS,
            )
        }

        else -> {
            null
        }
    }

class IgnoredModulesViewModel internal constructor(
    private val moduleRepository: ModuleRepository,
    private val libraryRepository: LibraryRepository,
    private val validateDraft: (draft: String, keywords: List<String>) -> String?,
    private val formatLoadError: (Throwable) -> String,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    constructor(
        container: AppContainer,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(
        moduleRepository = container.moduleRepository,
        libraryRepository = container.libraryRepository,
        validateDraft = { draft, currentKeywords ->
            validateKeywordDraft(container.appContext, draft, currentKeywords)
        },
        formatLoadError = { error ->
            error.toUserMessage(container.appContext, R.string.library_load_failed)
        },
        computeDispatcher = computeDispatcher,
    )

    private data class DraftPreviewCount(
        val catalog: List<Module>,
        val key: String,
        val count: Int,
    )

    private val _state = MutableStateFlow(IgnoredModulesUiState())
    val state = _state.asStateFlow()

    /** Null until the index loads; keyword editing must not depend on it. */
    private var index: List<Module>? = null
    private var byPackage: Map<String, Module> = emptyMap()
    private var ignored: Set<String> = emptySet()
    private var keywords: List<String> = emptyList()
    private var cachedCatalogRef: List<Module>? = null
    private val keywordCountCache: MutableMap<String, Int> = mutableMapOf()
    private var draftPreviewCache: DraftPreviewCount? = null
    private var rebuildJob: Job? = null
    private var draftMatchJob: Job? = null
    private val loader = SingleLoadRunner(viewModelScope)

    init {
        viewModelScope.launch {
            libraryRepository.hiddenModules.collect { value ->
                ignored = value.packages
                keywords = value.keywords
                rebuild()
            }
        }
        load()
    }

    fun restore(packageName: String) {
        viewModelScope.launch { libraryRepository.setModuleIgnored(packageName, ignored = false) }
    }

    fun openAddKeyword() {
        draftMatchJob?.cancel()
        _state.update {
            it.copy(
                isAddingKeyword = true,
                keywordDraft = "",
                keywordError = null,
                keywordMatchCount = null,
            )
        }
    }

    fun dismissAddKeyword() {
        draftMatchJob?.cancel()
        _state.update { it.copy(isAddingKeyword = false, keywordError = null) }
    }

    fun onKeywordDraftChange(draft: String) {
        draftMatchJob?.cancel()
        val modules = index
        if (modules == null || draft.trim().isEmpty()) {
            _state.update {
                it.copy(
                    keywordDraft = draft,
                    keywordError = null,
                    keywordMatchCount = null,
                )
            }
            return
        }
        val key = normalizeKeywordCacheKey(draft)
        val cachedCount =
            if (modules === cachedCatalogRef) {
                keywordCountCache[key]
                    ?: draftPreviewCache?.takeIf { it.catalog === modules && it.key == key }?.count
            } else {
                null
            }
        if (cachedCount != null) {
            draftPreviewCache = DraftPreviewCount(modules, key, cachedCount)
            _state.update {
                it.copy(
                    keywordDraft = draft,
                    keywordError = null,
                    keywordMatchCount = cachedCount,
                )
            }
            return
        }
        _state.update {
            it.copy(
                keywordDraft = draft,
                keywordError = null,
            )
        }
        draftMatchJob =
            viewModelScope.launch {
                val count = withContext(computeDispatcher) { countKeywordMatches(modules, draft) }
                if (index !== modules || _state.value.keywordDraft != draft) return@launch
                if (cachedCatalogRef === modules) {
                    draftPreviewCache = DraftPreviewCount(modules, key, count)
                }
                _state.update { it.copy(keywordMatchCount = count) }
            }
    }

    fun addKeyword() {
        val draft = _state.value.keywordDraft.trim()
        val message = validateDraft(draft, keywords)
        if (message != null) {
            _state.update { it.copy(keywordError = message) }
            return
        }
        val modules = index
        val key = normalizeKeywordCacheKey(draft)
        val previewCount =
            if (modules != null && modules === cachedCatalogRef) {
                draftPreviewCache?.takeIf { it.catalog === modules && it.key == key }?.count
                    ?: keywordCountCache[key]
            } else {
                null
            }
        draftMatchJob?.cancel()
        draftPreviewCache = null
        viewModelScope.launch {
            if (previewCount != null && index === modules && cachedCatalogRef === modules) {
                keywordCountCache[key] = previewCount
            }
            libraryRepository.addIgnoredKeyword(draft)
            draftMatchJob?.cancel()
            _state.update {
                it.copy(
                    isAddingKeyword = false,
                    keywordDraft = "",
                    keywordError = null,
                    keywordMatchCount = null,
                )
            }
        }
    }

    fun removeKeyword(keyword: String) {
        viewModelScope.launch { libraryRepository.removeIgnoredKeyword(keyword) }
    }

    fun refresh() = load()

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = index == null, error = null) } },
            load = {
                val modules = moduleRepository.getIndex(force = false)
                val mapped = withContext(computeDispatcher) { modules.associateBy { it.packageName } }
                modules to mapped
            },
            onSuccess = { (modules, mapped) ->
                if (cachedCatalogRef !== modules) {
                    cachedCatalogRef = modules
                    keywordCountCache.clear()
                    draftPreviewCache = null
                }
                index = modules
                byPackage = mapped
                _state.update { it.copy(isLoading = false) }
                rebuild()
            },
            onFailure = { error ->
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = formatLoadError(error),
                    )
                }
            },
        )
    }

    private fun rebuild() {
        val currentIndex = index
        val currentByPackage = byPackage
        val currentIgnored = ignored
        val currentKeywords = keywords
        val currentDraft = _state.value.keywordDraft
        val cachedCounts =
            if (currentIndex != null && currentIndex === cachedCatalogRef) {
                keywordCountCache.toMap()
            } else {
                emptyMap()
            }
        rebuildJob?.cancel()
        rebuildJob =
            viewModelScope.launch {
                val snapshot =
                    withContext(computeDispatcher) {
                        buildIgnoredModulesSnapshot(
                            modules = currentIndex,
                            byPackage = currentByPackage,
                            ignored = currentIgnored,
                            keywords = currentKeywords,
                            draft = currentDraft,
                            cachedKeywordCounts = cachedCounts,
                        )
                    }
                if (
                    index !== currentIndex ||
                    byPackage !== currentByPackage ||
                    ignored != currentIgnored ||
                    keywords != currentKeywords
                ) {
                    return@launch
                }
                if (currentIndex != null && currentIndex === cachedCatalogRef) {
                    val activeKeys = HashSet<String>(snapshot.keywords.size)
                    snapshot.keywords.forEach { item ->
                        val key = normalizeKeywordCacheKey(item.keyword)
                        activeKeys += key
                        item.matchCount?.let { count ->
                            keywordCountCache[key] = count
                        }
                    }
                    keywordCountCache.keys.retainAll(activeKeys)
                    if (_state.value.keywordDraft == currentDraft && snapshot.keywordMatchCount != null) {
                        draftPreviewCache =
                            DraftPreviewCount(
                                catalog = currentIndex,
                                key = normalizeKeywordCacheKey(currentDraft),
                                count = snapshot.keywordMatchCount,
                            )
                    }
                }
                _state.update { current ->
                    current.copy(
                        items = snapshot.items,
                        keywords = snapshot.keywords,
                        keywordMatchCount =
                            if (current.keywordDraft == currentDraft) {
                                snapshot.keywordMatchCount
                            } else {
                                current.keywordMatchCount
                            },
                    )
                }
            }
    }
}

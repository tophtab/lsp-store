package io.github.tophtab.lspstore.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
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
    val keywordItems =
        keywords.map { keyword ->
            IgnoredKeywordItem(
                keyword = keyword,
                matchCount = modules?.let { countKeywordMatches(it, keyword) },
            )
        }
    val draftCount =
        if (modules == null || draft.trim().isEmpty()) {
            null
        } else {
            countKeywordMatches(modules, draft)
        }
    return IgnoredModulesSnapshot(
        items = items,
        keywords = keywordItems,
        keywordMatchCount = draftCount,
    )
}

class IgnoredModulesViewModel(
    private val container: AppContainer,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val libraryRepository = container.libraryRepository

    private val _state = MutableStateFlow(IgnoredModulesUiState())
    val state = _state.asStateFlow()

    /** Null until the index loads; keyword editing must not depend on it. */
    private var index: List<Module>? = null
    private var byPackage: Map<String, Module> = emptyMap()
    private var ignored: Set<String> = emptySet()
    private var keywords: List<String> = emptyList()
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
                _state.update { it.copy(keywordMatchCount = count) }
            }
    }

    fun addKeyword() {
        val draft = _state.value.keywordDraft.trim()
        val message = validate(draft)
        if (message != null) {
            _state.update { it.copy(keywordError = message) }
            return
        }
        viewModelScope.launch {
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

    private fun validate(draft: String): String? {
        val context = container.appContext
        return when {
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
    }

    private fun load() {
        loader.launch(
            onStart = { _state.update { it.copy(isLoading = index == null, error = null) } },
            load = {
                val modules = moduleRepository.getIndex(force = false)
                val mapped = withContext(computeDispatcher) { modules.associateBy { it.packageName } }
                modules to mapped
            },
            onSuccess = { (modules, mapped) ->
                index = modules
                byPackage = mapped
                _state.update { it.copy(isLoading = false) }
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
        val currentIndex = index
        val currentByPackage = byPackage
        val currentIgnored = ignored
        val currentKeywords = keywords
        val currentDraft = _state.value.keywordDraft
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

package io.github.tophtab.lspstore.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.usecase.resolveHistoryChangelogs
import io.github.tophtab.lspstore.ui.components.htmlToPlainText
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HistoryChangelogRelease(
    val release: Release,
    val plainNotes: String?,
)

sealed interface HistoryChangelogState {
    data object Loading : HistoryChangelogState

    data class Loaded(
        val releases: List<HistoryChangelogRelease>,
    ) : HistoryChangelogState

    data class Error(
        val message: String,
    ) : HistoryChangelogState
}

internal suspend fun prepareHistoryChangelogs(
    entry: InstallHistoryEntry,
    detail: ModuleDetail,
    parseHtml: (String?) -> String? = ::htmlToPlainText,
): List<HistoryChangelogRelease> =
    withContext(Dispatchers.Default) {
        resolveHistoryChangelogs(entry, detail).map { release ->
            HistoryChangelogRelease(
                release = release,
                plainNotes = parseHtml(release.descriptionHtml),
            )
        }
    }

data class InstallHistoryUiState(
    val isLoading: Boolean = true,
    val entries: List<InstallHistoryEntry> = emptyList(),
    val expandedIds: Set<String> = emptySet(),
    val changelogs: Map<String, HistoryChangelogState> = emptyMap(),
)

class InstallHistoryViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val historyRepository = container.installHistoryRepository
    private val moduleRepository = container.moduleRepository

    private val _state = MutableStateFlow(InstallHistoryUiState())
    val state = _state.asStateFlow()

    private val changelogJobs = mutableMapOf<String, Job>()

    init {
        viewModelScope.launch {
            historyRepository.entries.collect { entries ->
                val validIds = entries.mapTo(HashSet()) { it.id }
                _state.update { current ->
                    current.copy(
                        isLoading = false,
                        entries = entries,
                        expandedIds = current.expandedIds.filterTo(HashSet()) { it in validIds },
                    )
                }
            }
        }
    }

    fun toggleExpand(entry: InstallHistoryEntry) {
        val id = entry.id
        val current = _state.value
        if (id in current.expandedIds) {
            collapse(setOf(id))
            return
        }

        _state.update { it.copy(expandedIds = it.expandedIds + id) }
        if (!entry.succeeded) return
        val existing = current.changelogs[id]
        if (existing is HistoryChangelogState.Loaded || existing is HistoryChangelogState.Loading) return
        loadChangelog(entry)
    }

    fun retryChangelog(entry: InstallHistoryEntry) {
        if (!entry.succeeded) return
        loadChangelog(entry)
    }

    fun collapseOffscreen(visibleIds: Set<String>) {
        if (visibleIds.isEmpty()) return
        val toCollapse = _state.value.expandedIds.filterTo(HashSet()) { it !in visibleIds }
        if (toCollapse.isNotEmpty()) collapse(toCollapse)
    }

    private fun collapse(ids: Set<String>) {
        val current = _state.value
        val dropLoading =
            ids.filterTo(HashSet()) { id ->
                (current.changelogs[id] is HistoryChangelogState.Loading).also { loading ->
                    if (loading) changelogJobs.remove(id)?.cancel()
                }
            }
        _state.update { state ->
            state.copy(
                expandedIds = state.expandedIds - ids,
                changelogs = if (dropLoading.isEmpty()) state.changelogs else state.changelogs - dropLoading,
            )
        }
    }

    fun clearAll() {
        changelogJobs.values.forEach { it.cancel() }
        changelogJobs.clear()
        _state.update {
            it.copy(
                expandedIds = emptySet(),
                changelogs = emptyMap(),
            )
        }
        viewModelScope.launch {
            historyRepository.clear()
        }
    }

    private fun loadChangelog(entry: InstallHistoryEntry) {
        val id = entry.id
        changelogJobs.remove(id)?.cancel()
        _state.update { it.copy(changelogs = it.changelogs + (id to HistoryChangelogState.Loading)) }
        var launchedJob: Job? = null
        launchedJob =
            viewModelScope.launch {
                try {
                    val state =
                        runCatchingCancellable {
                            val detail = moduleRepository.getDetail(entry.repoPackageName)
                            HistoryChangelogState.Loaded(prepareHistoryChangelogs(entry, detail))
                        }.getOrElse { error ->
                            HistoryChangelogState.Error(error.toUserMessage(container.appContext, R.string.detail_load_failed))
                        }
                    _state.update { current -> current.copy(changelogs = current.changelogs + (id to state)) }
                } finally {
                    if (changelogJobs[id] === launchedJob) changelogJobs.remove(id)
                }
            }
        changelogJobs[id] = launchedJob
    }
}

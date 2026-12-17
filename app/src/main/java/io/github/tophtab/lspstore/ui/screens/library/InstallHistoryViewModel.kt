package io.github.tophtab.lspstore.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.usecase.resolveHistoryChangelogs
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HistoryChangelogState {
    data object Loading : HistoryChangelogState
    data class Loaded(val releases: List<Release>) : HistoryChangelogState
    data class Error(val message: String) : HistoryChangelogState
}

data class InstallHistoryUiState(
    val isLoading: Boolean = true,
    val entries: List<InstallHistoryEntry> = emptyList(),
    val expandedIds: Set<String> = emptySet(),
    val changelogs: Map<String, HistoryChangelogState> = emptyMap(),
)

class InstallHistoryViewModel(private val container: AppContainer) : ViewModel() {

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
            if (current.changelogs[id] is HistoryChangelogState.Loading) {
                changelogJobs.remove(id)?.cancel()
                _state.update {
                    it.copy(
                        expandedIds = it.expandedIds - id,
                        changelogs = it.changelogs - id,
                    )
                }
            } else {
                _state.update { it.copy(expandedIds = it.expandedIds - id) }
            }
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

    /**
     * Automatically collapses any expanded entries that have scrolled
     * completely out of the viewport, while keeping already-loaded changelogs
     * cached for instant re-expansion.
     */
    fun collapseOffscreen(visibleIds: Set<String>) {
        if (visibleIds.isEmpty()) return
        val current = _state.value
        val toCollapse = current.expandedIds.filter { it !in visibleIds }
        if (toCollapse.isEmpty()) return
        val dropLoading = mutableSetOf<String>()
        toCollapse.forEach { id ->
            if (current.changelogs[id] is HistoryChangelogState.Loading) {
                changelogJobs.remove(id)?.cancel()
                dropLoading += id
            }
        }
        _state.update { state ->
            state.copy(
                expandedIds = state.expandedIds - toCollapse.toSet(),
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
        lateinit var launchedJob: Job
        launchedJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val releases = runCatchingCancellable {
                    val detail = moduleRepository.getDetail(entry.repoPackageName)
                    resolveHistoryChangelogs(entry, detail)
                }.getOrElse { error ->
                    val message = error.toUserMessage(container.appContext, R.string.detail_load_failed)
                    _state.update { current ->
                        current.copy(changelogs = current.changelogs + (id to HistoryChangelogState.Error(message)))
                    }
                    return@launch
                }
                _state.update { current ->
                    current.copy(changelogs = current.changelogs + (id to HistoryChangelogState.Loaded(releases)))
                }
            } finally {
                if (changelogJobs[id] === launchedJob) changelogJobs.remove(id)
            }
        }
        changelogJobs[id] = launchedJob
        launchedJob.start()
    }

    companion object {
        fun factory(container: AppContainer) = viewModelFactory {
            initializer { InstallHistoryViewModel(container) }
        }
    }
}

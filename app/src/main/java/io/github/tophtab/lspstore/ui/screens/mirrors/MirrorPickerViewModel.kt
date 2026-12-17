package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.MIRRORS
import io.github.tophtab.lspstore.data.remote.Mirror
import io.github.tophtab.lspstore.di.AppContainer

data class MirrorUiState(
    val mirrors: List<Mirror> = MIRRORS,
    val preferred: String = "",
    val latencies: Map<String, Long> = emptyMap(),
    val failures: Set<String> = emptySet(),
    val testing: Boolean = false,
    val message: String? = null,
)

class MirrorPickerViewModel(private val container: AppContainer) : ViewModel() {

    private val settingsRepository = container.settingsRepository
    private val tester = container.mirrorTester
    private val appContext = container.appContext

    private val _state = MutableStateFlow(MirrorUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.preferredMirror.collect { host ->
                _state.update { it.copy(preferred = host) }
            }
        }
        testAll()
    }

    fun select(host: String) {
        viewModelScope.launch {
            settingsRepository.setPreferredMirror(host)
            _state.update {
                it.copy(message = appContext.getString(R.string.mirror_saved))
            }
        }
    }

    fun testAll() {
        if (_state.value.testing) return
        _state.update { it.copy(testing = true, latencies = emptyMap(), failures = emptySet()) }
        viewModelScope.launch {
            try {
                val results = coroutineScope {
                    MIRRORS.map { mirror ->
                        async { mirror.host to tester.test(mirror) }
                    }.awaitAll().toMap()
                }
                _state.update {
                    it.copy(
                        latencies = results.mapNotNull { (host, result) ->
                            result.getOrNull()?.let { latency -> host to latency }
                        }.toMap(),
                        failures = results.filterValues { it.isFailure }.keys,
                    )
                }
            } finally {
                _state.update { it.copy(testing = false) }
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    companion object {
        fun factory(container: AppContainer) = viewModelFactory {
            initializer { MirrorPickerViewModel(container) }
        }
    }
}

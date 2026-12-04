package io.github.tophtab.lspstore.ui.screens.diagnose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.data.diagnose.CrashReport
import io.github.tophtab.lspstore.data.diagnose.DoctorException
import io.github.tophtab.lspstore.di.AppContainer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CrashDoctorUiState(
    val running: Boolean = false,
    val report: CrashReport? = null,
    val error: String? = null,
)

class CrashDoctorViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(CrashDoctorUiState())
    val state = _state.asStateFlow()

    fun run() {
        if (_state.value.running) return
        viewModelScope.launch {
            _state.update { it.copy(running = true, error = null) }
            try {
                val report = container.crashDoctor.diagnose()
                _state.update { it.copy(running = false, report = report) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (e: DoctorException) {
                _state.update { it.copy(running = false, error = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(running = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { CrashDoctorViewModel(container) }
        }
    }
}

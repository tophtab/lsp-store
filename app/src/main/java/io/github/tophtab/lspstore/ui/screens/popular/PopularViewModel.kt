package io.github.tophtab.lspstore.ui.screens.popular

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.tophtab.lspstore.data.popular.PopularPeriod
import io.github.tophtab.lspstore.data.popular.PopularRanking
import io.github.tophtab.lspstore.di.AppContainer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PopularUiState(
    val period: PopularPeriod = PopularPeriod.WEEK,
    val loading: Boolean = true,
    val ranking: PopularRanking? = null,
    val error: String? = null,
)

class PopularViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(PopularUiState())
    val state = _state.asStateFlow()
    private var job: Job? = null

    init {
        load(PopularPeriod.WEEK, force = false)
    }

    fun select(period: PopularPeriod) {
        if (period == _state.value.period && _state.value.ranking != null) return
        load(period, force = false)
    }

    fun refresh() = load(_state.value.period, force = true)

    private fun load(period: PopularPeriod, force: Boolean) {
        job?.cancel()
        _state.update { it.copy(period = period, loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                val ranking = container.popularRepository.ranking(period, forceRefresh = force)
                _state.update { it.copy(loading = false, ranking = ranking) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { PopularViewModel(container) }
        }
    }
}

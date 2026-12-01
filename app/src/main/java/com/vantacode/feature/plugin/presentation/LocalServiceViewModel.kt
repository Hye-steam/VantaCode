package com.vantacode.feature.plugin.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vantacode.feature.plugin.data.LocalServiceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 抽屉里那个本地服务开关的状态机。
 *
 * 单独一个 ViewModel 而不是塞进 AIAgentViewModel：后者构造参数已经二十多个，
 * 而且这个开关只服务抽屉这一处，没必要污染会话层。
 */
@HiltViewModel
class LocalServiceViewModel @Inject constructor(
    private val repository: LocalServiceRepository
) : ViewModel() {

    data class UiState(
        val running: Boolean = false,
        val busy: Boolean = false,
        val error: String? = null
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            repository.running.collect { running ->
                _state.value = _state.value.copy(running = running)
            }
        }
        viewModelScope.launch {
            repository.busy.collect { busy ->
                _state.value = _state.value.copy(busy = busy)
            }
        }
    }

    /** 抽屉每次打开都查一次：服务可能被外部启停，不能只信内存里的值。 */
    fun refresh() {
        viewModelScope.launch { repository.refresh() }
    }

    fun setRunning(on: Boolean) {
        viewModelScope.launch {
            val result = if (on) repository.start() else repository.stop()
            _state.value = _state.value.copy(
                error = result.exceptionOrNull()?.message
            )
        }
    }

    fun consumeError() {
        _state.value = _state.value.copy(error = null)
    }
}

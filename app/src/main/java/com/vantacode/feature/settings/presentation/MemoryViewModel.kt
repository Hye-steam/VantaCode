package com.vantacode.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vantacode.feature.agent.domain.memory.Memory
import com.vantacode.feature.agent.domain.memory.MemoryRepository
import com.vantacode.feature.agent.domain.memory.MemoryScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 记忆设置页的 UI 状态。 */
data class MemoryUiState(
    val globalMemories: List<Memory> = emptyList(),
    val projectMemories: List<Memory> = emptyList(),
    /** 当前项目根目录；为空表示没有可用项目，项目级记忆不可编辑。 */
    val projectRoot: String? = null,
    val loading: Boolean = true,
    /** 操作结果提示，展示后由 UI 清空。 */
    val message: String? = null
)

/**
 * 记忆设置页的 ViewModel。
 *
 * 记忆分全局和项目两级：全局存在 aicode 目录的 memory/ 下，跨项目共享；
 * 项目级存在各项目自己的 .aicode/memory/ 下，只在该项目生效。
 * 同名时项目级优先覆盖全局级（与注入系统提示词时的合并顺序一致）。
 */
@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val repository: MemoryRepository,
    private val sessionUseCase: com.vantacode.feature.agent.domain.session.SessionUseCase
) : ViewModel() {

    private val _state = MutableStateFlow(MemoryUiState())
    val state: StateFlow<MemoryUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    /**
     * 重新扫描两级记忆。
     *
     * 项目根目录取最近一次会话的 workspacePath：设置页是全局入口，
     * 没有「当前项目」的概念，用最近使用的项目最贴近用户预期。
     */
    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true)
            val projectRoot = withContext(Dispatchers.IO) {
                runCatching {
                    sessionUseCase.getMostRecentSessionOfWorkspace("")?.workspacePath
                }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            val all = withContext(Dispatchers.IO) {
                runCatching { repository.listMemories(projectRoot) }.getOrDefault(emptyList())
            }
            _state.value = MemoryUiState(
                globalMemories = all.filter { it.scope == MemoryScope.GLOBAL }.sortedBy { it.name.lowercase() },
                projectMemories = all.filter { it.scope == MemoryScope.PROJECT }.sortedBy { it.name.lowercase() },
                projectRoot = projectRoot,
                loading = false
            )
        }
    }

    fun save(name: String, description: String, content: String, scope: MemoryScope) {
        if (name.isBlank()) {
            _state.value = _state.value.copy(message = "名称不能为空")
            return
        }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    repository.saveMemory(name.trim(), description.trim(), content, scope, _state.value.projectRoot)
                }.getOrDefault(false)
            }
            _state.value = _state.value.copy(
                message = if (ok) "已保存「$name」" else "保存失败：项目级记忆需要先有可用的项目目录"
            )
            if (ok) refresh()
        }
    }

    fun delete(name: String, scope: MemoryScope) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    repository.deleteMemory(name, scope, _state.value.projectRoot)
                }.getOrDefault(false)
            }
            _state.value = _state.value.copy(message = if (ok) "已删除「$name」" else "删除失败")
            if (ok) refresh()
        }
    }

    fun clearMessage() {
        if (_state.value.message != null) _state.value = _state.value.copy(message = null)
    }
}

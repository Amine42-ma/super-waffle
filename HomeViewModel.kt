package com.amine.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amine.app.ai.ApiException
import com.amine.app.data.model.ApiSettings
import com.amine.app.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUi(
    val description: String = "",
    val planning: Boolean = false,
    val error: String? = null
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    private val _ui = MutableStateFlow(HomeUi())
    val ui: StateFlow<HomeUi> = _ui.asStateFlow()

    val projects = container.projectRepository.projects
    val live = container.runner.live

    /** null = لم تُقرأ الإعدادات بعد. */
    val settings: StateFlow<ApiSettings?> = container.settingsRepository.settings
        .map<ApiSettings, ApiSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var planJob: Job? = null

    fun onDescription(value: String) = _ui.update { it.copy(description = value, error = null) }

    fun createPlan(onCreated: (String) -> Unit) {
        val description = _ui.value.description.trim()
        if (description.length < 5 || _ui.value.planning) return
        _ui.update { it.copy(planning = true, error = null) }
        planJob = viewModelScope.launch {
            try {
                val project = container.planner.createProject(description)
                _ui.update { it.copy(planning = false, description = "") }
                onCreated(project.id)
            } catch (e: CancellationException) {
                _ui.update { it.copy(planning = false) }
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(planning = false, error = e.message) }
            } catch (e: Exception) {
                _ui.update {
                    it.copy(planning = false, error = "خطأ غير متوقع: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun cancelPlanning() {
        planJob?.cancel()
    }

    fun delete(projectId: String) {
        if (container.runner.live.value.projectId == projectId && container.runner.live.value.running) return
        viewModelScope.launch { container.projectRepository.delete(projectId) }
    }
}

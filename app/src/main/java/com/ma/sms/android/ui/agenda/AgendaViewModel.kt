package com.ma.sms.android.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ma.sms.android.data.model.AgendaDossierItem
import com.ma.sms.android.data.repository.DossierRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AgendaUiState(
    val items: List<AgendaDossierItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null
)

class AgendaViewModel(private val repository: DossierRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(AgendaUiState())
    val uiState: StateFlow<AgendaUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            repository.getAgenda()
                .onSuccess { items -> _uiState.value = _uiState.value.copy(items = items, isLoading = false) }
                .onFailure {
                    val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: "Impossible de charger l'agenda."
                    _uiState.value = _uiState.value.copy(isLoading = false, error = msg)
                }
        }
    }
}

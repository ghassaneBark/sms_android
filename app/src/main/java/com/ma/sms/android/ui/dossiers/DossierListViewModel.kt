package com.ma.sms.android.ui.dossiers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ma.sms.android.data.model.Dossier
import com.ma.sms.android.data.repository.DossierRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

data class DossierListUiState(
    val dossiers: List<Dossier> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val lastSyncedAt: Long? = null,
    // Par defaut, les dossiers injoignables (relance assure sans reponse) sont masques - meme
    // defaut que le backend (scope "mine") et que le web.
    val includeInjoignable: Boolean = false
)

class DossierListViewModel(private val repository: DossierRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(DossierListUiState())
    val uiState: StateFlow<DossierListUiState> = _uiState

    init {
        // Affiche immediatement le cache local (y compris 100% hors ligne, ou pendant le premier
        // chargement reseau), puis se tient a jour a chaque ecriture du cache (cacheDossierList,
        // appelee ci-dessous apres chaque fetch reseau reussi).
        viewModelScope.launch {
            repository.observeCachedDossierList().collect { cached ->
                _uiState.value = _uiState.value.copy(dossiers = cached)
            }
        }
        loadDossiers()
    }

    fun toggleIncludeInjoignable(value: Boolean) {
        _uiState.value = _uiState.value.copy(includeInjoignable = value)
        loadDossiers()
    }

    fun loadDossiers() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            repository.getDossiers(_uiState.value.includeInjoignable)
                .onSuccess { dossiers ->
                    repository.cacheDossierList(dossiers)
                    // Lu AVANT copy() : un appel suspendu dans copy() repart d'un etat perime et ecrase la
                    // liste recue entre-temps par observeCachedDossierList (liste vide a tort).
                    val syncedAt = repository.getLastSyncedAt()
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        lastSyncedAt = syncedAt
                    )
                }
                .onFailure {
                    val syncedAt = repository.getLastSyncedAt()
                    // Pas d'ecran d'erreur bloquant si on a deja quelque chose en cache a montrer :
                    // l'agent terrain doit pouvoir continuer a travailler hors connexion.
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        lastSyncedAt = syncedAt,
                        error = if (_uiState.value.dossiers.isEmpty())
                            "Impossible de charger les dossiers : ${it.message}"
                        else null
                    )
                }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isRefreshing = true, error = null)
            repository.getDossiers(_uiState.value.includeInjoignable)
                .onSuccess { dossiers ->
                    repository.cacheDossierList(dossiers)
                    // Lu AVANT copy() : un appel suspendu dans copy() repart d'un etat perime et ecrase la
                    // liste recue entre-temps par observeCachedDossierList (liste vide a tort).
                    val syncedAt = repository.getLastSyncedAt()
                    _uiState.value = _uiState.value.copy(
                        isRefreshing = false,
                        lastSyncedAt = syncedAt
                    )
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        isRefreshing = false,
                        error = if (_uiState.value.dossiers.isEmpty()) "Erreur lors du rafraîchissement." else null
                    )
                }
        }
    }
}

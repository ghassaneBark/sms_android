package com.ma.sms.android.ui.agenda

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ma.sms.android.data.model.AgendaDossierItem
import com.ma.sms.android.data.repository.DossierRepository

/**
 * "Mon agenda" (lecture seule) : dossiers de l'agent terrain connecte ayant un RDV fixe (cf.
 * backend DossierService.getAgenda), groupes par date - leur permet de retrouver les dossiers
 * masques de la liste principale (DossierListScreen) tant que leur RDV est dans le futur.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgendaScreen(
    repository: DossierRepository,
    onDossierClick: (Long) -> Unit,
    onBack: () -> Unit
) {
    val vm: AgendaViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return AgendaViewModel(repository) as T
        }
    })
    val state by vm.uiState.collectAsState()
    val grouped = remember(state.items) { state.items.groupBy { it.dateRdv ?: "" } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mon agenda") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.load() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Rafraîchir")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        }
    ) { padding ->
        when {
            state.isLoading && state.items.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.error != null && state.items.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
                        Text(state.error ?: "", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
                        Button(onClick = { vm.load() }) { Text("Réessayer") }
                    }
                }
            }
            state.items.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text("Aucun rendez-vous planifié.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    grouped.toSortedMap().forEach { (date, items) ->
                        item {
                            Text(
                                date,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        items(items) { dossierItem -> AgendaItemCard(dossierItem, onDossierClick) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgendaItemCard(item: AgendaDossierItem, onClick: (Long) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable { onClick(item.id) }) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.reference ?: "Dossier #${item.id}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (!item.assureNom.isNullOrBlank()) {
                Text(item.assureNom, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!item.commentaire.isNullOrBlank()) {
                Text(item.commentaire, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

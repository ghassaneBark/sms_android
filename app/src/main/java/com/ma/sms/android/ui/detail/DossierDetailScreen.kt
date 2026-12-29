package com.ma.sms.android.ui.detail

import com.ma.sms.android.ui.libelleEtat
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.rememberAsyncImagePainter
import com.ma.sms.android.SmsApplication
import com.ma.sms.android.data.model.ContactAssureStatut
import com.ma.sms.android.data.model.DocumentSinistre
import com.ma.sms.android.data.model.Dossier
import com.ma.sms.android.data.model.DossierMessage
import com.ma.sms.android.data.repository.DossierRepository
import com.ma.sms.android.ui.components.OfflineBanner
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

// --- Angles véhicule ---
data class VehicleAngle(val label: String, val required: Boolean)

// Ordre circulaire (tour du vehicule dans un seul sens) pour que l'agent terrain n'ait pas a
// faire d'allers-retours : face avant -> coin avant droit -> flanc droit -> coin arriere droit ->
// face arriere -> coin arriere gauche -> flanc gauche -> coin avant gauche, puis interieur.
val VEHICLE_ANGLES = listOf(
    VehicleAngle("Face avant",      required = true),
    VehicleAngle("Avant droit",     required = true),
    VehicleAngle("Latérale droite", required = true),
    VehicleAngle("Arrière droit",   required = true),
    VehicleAngle("Face arrière",    required = true),
    VehicleAngle("Arrière gauche",  required = true),
    VehicleAngle("Latérale gauche", required = true),
    VehicleAngle("Avant gauche",    required = true),
    VehicleAngle("Tableau de bord", required = true),
    VehicleAngle("N°CHAS",         required = true),
    VehicleAngle("Intérieur",       required = true)
)

private const val EXTRA_VEHICLE_PHOTO_MARKER = "Photo supplementaire"
const val EXTRA_VEHICLE_PHOTO_PREFIX = "Photos vehicules - $EXTRA_VEHICLE_PHOTO_MARKER"

// Type de document pour une photo supplementaire selon l'etat courant (avant/en cours/apres
// reparation) : indispensable pour que le verrouillage cote backend (qui se base sur le type)
// s'applique correctement une fois la phase passee.
fun extraVehiclePhotoDocTypeForState(etat: String?): String = when (etat) {
    "ATTENTE_EXPERTISE_SR"        -> "PHOTOS EN COURS DE REPARATION - $EXTRA_VEHICLE_PHOTO_MARKER"
    "ATTENTE_PHOTO_FIN_REPARATION" -> "PHOTO APRES REPARATION - $EXTRA_VEHICLE_PHOTO_MARKER"
    else                           -> EXTRA_VEHICLE_PHOTO_PREFIX
}

fun isExtraVehiclePhotoDocType(docType: String?): Boolean =
    docType?.contains(EXTRA_VEHICLE_PHOTO_MARKER) == true

// Phase agent terrain a laquelle appartient un type de document donne (miroir de la logique
// cote backend DossierDocumentService.resolveAgentTerrainPhaseForDocumentType) : null si le
// document n'est pas lie a une phase agent terrain particuliere (ex: Carte grise, Permis...).
fun resolveAgentTerrainPhaseForDocType(docType: String?): String? {
    val type = docType?.trim().orEmpty()
    return when {
        type.startsWith("PHOTO APRES REPARATION") -> "ATTENTE_PHOTO_FIN_REPARATION"
        type.startsWith("PHOTOS EN COURS DE REPARATION") -> "ATTENTE_EXPERTISE_SR"
        type.startsWith("Photos vehicules") -> "AFFECTATION_AGENT_TERRAIN"
        else -> null
    }
}

private val AGENT_TERRAIN_STATES = setOf(
    "AFFECTATION_AGENT_TERRAIN",
    "ATTENTE_EXPERTISE_SR",
    "ATTENTE_PHOTO_FIN_REPARATION"
)

// Hors des 3 phases agent terrain (et du dossier express), le backend refuse (403) les photos "avant reparation" et les
// autres pieces : l'ecran detail (ouvert depuis Mes dossiers, l'agenda ou une notification) ne doit
// donc plus proposer de capture, cf. dossier 2508 le 28/12/2026 (photos prises apres Fin de mission).
fun captureAutoriseePourEtat(etat: String?): Boolean =
    etat == null || etat in AGENT_TERRAIN_STATES || etat == "TRAITEMENT_DOSSIER_EXPRESS"

// Seules les photos "en cours" / "apres reparation" sont acceptees quel que soit l'etat (contribution).
fun photoEnvoyablePourEtat(docType: String?, etat: String?): Boolean =
    captureAutoriseePourEtat(etat) ||
        resolveAgentTerrainPhaseForDocType(docType) in REPAIR_PHASE_STATES

// Ordre des 3 phases photo agent terrain, avec leur libelle d'affichage : sert a la section
// "Photos des etapes precedentes" (consultation uniquement, voir PreviousPhasePhotosCard).
private val AGENT_TERRAIN_PHASE_LABELS = linkedMapOf(
    "AFFECTATION_AGENT_TERRAIN" to "Avant réparation",
    "ATTENTE_EXPERTISE_SR" to "En cours de réparation",
    "ATTENTE_PHOTO_FIN_REPARATION" to "Après réparation"
)

// Phases autres que l'etat courant : une phase qui n'a pas encore eu lieu n'a simplement aucun
// document, donc ce filtre suffit a ne montrer que du contenu reellement "precedent" sans avoir
// a raisonner sur l'ordre chronologique explicitement.
fun previousAgentTerrainPhases(etat: String?): List<String> =
    AGENT_TERRAIN_PHASE_LABELS.keys.filter { it != etat }

// En cours de reparation / apres reparation : on ne montre plus les pieces des phases
// precedentes (photos avant reparation, permis, CIN, garantie, justificatifs, factures),
// seules Carte grise et Attestation assurance restent visibles, en consultation uniquement.
private val REPAIR_PHASE_STATES = setOf(
    "ATTENTE_EXPERTISE_SR",
    "ATTENTE_PHOTO_FIN_REPARATION"
)

private val CONSULTABLE_ONLY_DOC_TYPES_DURING_REPAIR = setOf(
    "Carte grise",
    "Attestation assurance"
)

// Autres pieces (non photos) typiquement fournies par l'agent terrain lors de sa mission.
private val GENERAL_AGENT_TERRAIN_DOCUMENT_TYPES = setOf(
    "Carte grise",
    "Permis de conduite",
    "CIN",
    "Attestation assurance",
    "Garantie",
    "Constat amiable",
    "Déclaration sur l'honneur",
    "Déclaration des autorités de sécurité",
    "Déclaration des autorités de sécurité - PV",
    "Déclaration des autorités de sécurité - Récépissé"
)

// Verrouillage en suppression uniquement (l'ajout via uploadDocument n'est jamais bloque,
// cf. DossierDocumentService cote backend : EN_ATTENTE_COMPLEMENT_DOCUMENT sert a completer
// des pieces manquantes meme hors phase agent terrain).
fun isDocTypeLockedForState(docType: String?, currentEtat: String?): Boolean {
    val phase = resolveAgentTerrainPhaseForDocType(docType)
    if (phase != null) {
        return phase != currentEtat
    }
    // Carte grise / Attestation assurance : consultables uniquement (non modifiables) une fois
    // en reparation ou apres reparation, meme si elles etaient encore editables juste avant.
    if (docType?.trim() in CONSULTABLE_ONLY_DOC_TYPES_DURING_REPAIR && currentEtat in REPAIR_PHASE_STATES) {
        return true
    }
    if (docType?.trim() in GENERAL_AGENT_TERRAIN_DOCUMENT_TYPES) {
        return currentEtat !in AGENT_TERRAIN_STATES
    }
    return false
}

// Type de document angle selon l'état
fun angleDocTypeForState(angle: VehicleAngle, etat: String?): String = when (etat) {
    "ATTENTE_EXPERTISE_SR"        -> "PHOTOS EN COURS DE REPARATION - ${angle.label}"
    "ATTENTE_PHOTO_FIN_REPARATION" -> "PHOTO APRES REPARATION - ${angle.label}"
    else                           -> "Photos vehicules - ${angle.label}"
}

// Préfixe de fichier pour tracking selon l'état
fun angleFileKeyForState(angle: VehicleAngle, etat: String?): String {
    val prefix = when (etat) {
        "ATTENTE_EXPERTISE_SR"        -> "en-cours"
        "ATTENTE_PHOTO_FIN_REPARATION" -> "apres-reparation"
        else                           -> "vehicule"
    }
    val slug = angle.label.lowercase()
        .replace(" ", "-")
        .replace("é", "e").replace("è", "e").replace("ê", "e")
        .replace("à", "a").replace("â", "a")
    return "$prefix-$slug"
}

fun isAngleUploadedForState(angle: VehicleAngle, etat: String?, documents: List<DocumentSinistre>): Boolean =
    documents.any { doc ->
        (doc.originalFileName ?: doc.fileName ?: "").startsWith(angleFileKeyForState(angle, etat))
    }

// "En cours de reparation" n'a plus de croquis/angles (voir DossierDetailScreen, invocation de
// CarDiagramCard) : la condition "tous les angles requis faits" n'a donc plus de sens pour cet
// etat et doit etre consideree comme toujours remplie, sinon "Fin de mission" resterait bloque.
fun allRequiredAnglesDoneForState(etat: String?, documents: List<DocumentSinistre>): Boolean =
    etat == "ATTENTE_EXPERTISE_SR"
        || VEHICLE_ANGLES.filter { it.required }.all { isAngleUploadedForState(it, etat, documents) }

// Document deja envoye correspondant a un angle donne, pour permettre sa consultation.
fun findAngleDocument(angle: VehicleAngle, etat: String?, documents: List<DocumentSinistre>): DocumentSinistre? =
    documents.firstOrNull { doc ->
        (doc.originalFileName ?: doc.fileName ?: "").startsWith(angleFileKeyForState(angle, etat))
    }

// Garder les anciennes fonctions pour compatibilité CarDiagramCard
fun angleDocType(angle: VehicleAngle) = angleDocTypeForState(angle, null)
fun isAngleUploaded(angle: VehicleAngle, documents: List<DocumentSinistre>) =
    isAngleUploadedForState(angle, null, documents)
fun allRequiredAnglesDone(documents: List<DocumentSinistre>) =
    allRequiredAnglesDoneForState(null, documents)

private val OTHER_DOC_TYPES = listOf(
    "Carte grise",
    "Permis de conduite",
    "CIN",
    "Attestation assurance",
    "Garantie"
)

private val JUSTIFICATIF_SUBTYPES = listOf(
    "Constat amiable",
    "Déclaration sur l'honneur",
    "Déclaration des autorités de sécurité - PV",
    "Déclaration des autorités de sécurité - Récépissé"
)

private val FACTURE_TYPES = listOf("FACTURE PC ORIGINAL", "FACTURE PC RECUPERATION")

// Publique (pas private) : reutilisee par ui/express/DossierExpressScreen.kt.
fun extraDocTypesForEtat(etat: String?): List<String> = when (etat) {
    // En cours/apres reparation : la capture photo obligatoire de la phase se fait via le
    // diagramme (CarDiagramCard) ; Carte grise/Assurance sont consultables uniquement, donc
    // plus aucun bouton de capture generique n'est propose ici.
    "ATTENTE_EXPERTISE_SR" -> emptyList()
    "ATTENTE_PHOTO_FIN_REPARATION" -> emptyList()
    "ATTENTE_FIN_REPARATION" -> FACTURE_TYPES + OTHER_DOC_TYPES
    else -> OTHER_DOC_TYPES
}

// Libelle court affiche sur l'ecran de capture pour un docType donne
// Publique (pas private) : reutilisee par ui/search/DossierContributeScreen.kt.
fun cameraDisplayLabel(docType: String, etat: String?): String {
    VEHICLE_ANGLES.forEach { angle ->
        if (angleDocTypeForState(angle, etat) == docType) return angle.label
    }
    if (isExtraVehiclePhotoDocType(docType)) return "Photo supplémentaire véhicule"
    return docType
}

// --- Écran principal ---
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DossierDetailScreen(
    dossierId: Long,
    repository: DossierRepository,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val vm: DossierDetailViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return DossierDetailViewModel(dossierId, repository) as T
        }
    })
    val state by vm.uiState.collectAsState()

    val connectivityObserver = remember { (context.applicationContext as SmsApplication).connectivityObserver }
    val isConnected by connectivityObserver.isConnected.collectAsState()

    // Ouvre le fichier telecharge (piece jointe ou PDF accord sur devis) dans la visionneuse
    // systeme des qu'un telechargement aboutit.
    LaunchedEffect(state.fileToOpen) {
        val fileToOpen = state.fileToOpen ?: return@LaunchedEffect
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(fileToOpen.uri, fileToOpen.mimeType)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            vm.showError("Aucune application disponible pour ouvrir ce fichier.")
        }
        vm.fileOpenHandled()
    }

    var showFinMissionDialog by remember { mutableStateOf(false) }
    var showReassignDialog by remember { mutableStateOf(false) }
    var showRdvDialog by remember { mutableStateOf(false) }
    var rdvCommentaireDraft by remember { mutableStateOf("") }
    var messageDraft by remember { mutableStateOf("") }
    var showReclamationDialog by remember { mutableStateOf(false) }
    var contactCommentaireDraft by remember { mutableStateOf("") }
    var contactJustificatifFile by remember { mutableStateOf<File?>(null) }
    val contactJustificatifPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) contactJustificatifFile = copyUriToCacheFile(context, uri)
    }

    // File d'attente de captures pour l'ecran camera integre (CameraX) :
    // permet d'enchainer plusieurs photos sans quitter l'ecran de l'appli.
    var showCameraScreen by remember { mutableStateOf(false) }
    var cameraQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    var cameraQueueIndex by remember { mutableStateOf(0) }
    var pendingCameraQueue by remember { mutableStateOf<List<String>>(emptyList()) }

    fun openCameraQueue(queue: List<String>) {
        if (queue.isEmpty()) return
        cameraQueue = queue
        cameraQueueIndex = 0
        showCameraScreen = true
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results[Manifest.permission.CAMERA] == true) openCameraQueue(pendingCameraQueue)
        else vm.showError("Permission caméra refusée.")
        // La position est facultative (incrustee sur la photo si disponible) : son refus
        // ne bloque jamais l'ouverture de la camera.
    }

    fun launchCamera(docType: String) {
        val currentEtat = state.dossier?.etat
        if (!captureAutoriseePourEtat(currentEtat)) return
        // Si l'angle tape fait partie des angles vehicule requis, on enchaine
        // directement sur tous les angles encore manquants dans la meme session.
        val tappedAngle = VEHICLE_ANGLES.find { angleDocTypeForState(it, currentEtat) == docType }
        val queue = if (tappedAngle != null) {
            val missing = VEHICLE_ANGLES.filter { angle ->
                angle.required
                    && !isAngleUploadedForState(angle, currentEtat, state.documents)
                    && state.pendingPhotos.none { it.docType == angleDocTypeForState(angle, currentEtat) }
            }
            (listOf(tappedAngle) + missing.filter { it != tappedAngle })
                .distinct()
                .map { angleDocTypeForState(it, currentEtat) }
        } else {
            listOf(docType)
        }

        pendingCameraQueue = queue
        val hasCameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasLocationPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasCameraPermission && hasLocationPermission) {
            openCameraQueue(queue)
        } else {
            cameraPermissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }

    state.uploadSuccess?.let { LaunchedEffect(it) { kotlinx.coroutines.delay(3000); vm.dismissMessages() } }

    LaunchedEffect(Unit) {
        vm.navigateBack.collect { onBack() }
    }

    val etat = state.dossier?.etat
    val isPhotoFinReparationState = etat == "ATTENTE_PHOTO_FIN_REPARATION"
    // Reprise photo en attente : le croquis (CarDiagramCard) est masque (cf. plus bas), seule la
    // capture libre via "photos supplementaires" reste proposee -> exiger quand meme tous les
    // angles obligatoires bloquerait definitivement "Fin de mission", puisqu'il n'y a plus moyen
    // de les prendre.
    val requiredAnglesDone = allRequiredAnglesDoneForState(etat, state.documents) ||
        state.pendingPhotoRetakeRequest != null
    val hasPending = state.pendingPhotos.isNotEmpty()
    val captureAutorisee = captureAutoriseePourEtat(etat)

    if (showFinMissionDialog) {
        AlertDialog(
            onDismissRequest = { showFinMissionDialog = false },
            title = { Text("Fin de mission") },
            text = { Text("Confirmer la fin de mission ? Le dossier passera à l'état suivant.") },
            confirmButton = {
                TextButton(onClick = { showFinMissionDialog = false; vm.advanceState() }) {
                    Text("Confirmer", color = MaterialTheme.colorScheme.primary)
                }
            },
            dismissButton = { TextButton(onClick = { showFinMissionDialog = false }) { Text("Annuler") } }
        )
    }

    if (showReassignDialog) {
        AlertDialog(
            onDismissRequest = { showReassignDialog = false },
            title = { Text("Réaffecter à un autre agent terrain") },
            text = {
                when {
                    state.isLoadingAgentTerrainUsers -> Box(
                        Modifier.fillMaxWidth().padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) { CircularProgressIndicator() }
                    state.agentTerrainUsers.isEmpty() -> Text("Aucun autre agent terrain disponible.")
                    else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.agentTerrainUsers
                            .filter { it.id != state.dossier?.agentTerrainUserId }
                            .forEach { agent ->
                                TextButton(
                                    onClick = {
                                        showReassignDialog = false
                                        vm.reassignAgentTerrain(agent.id)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        listOfNotNull(agent.prenom, agent.nom).joinToString(" ").ifBlank { agent.username ?: agent.id },
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showReassignDialog = false }) { Text("Annuler") }
            }
        )
    }

    if (showRdvDialog) {
        val initialMillis = state.dossier?.dateRdv?.let {
            runCatching { java.time.LocalDate.parse(it).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
        }
        val todayMillis = remember {
            java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialMillis,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= todayMillis
            }
        )
        AlertDialog(
            onDismissRequest = { showRdvDialog = false },
            title = { Text("Reporter visite") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Choisissez le jour où l'expertise doit être faite. Le dossier n'apparaîtra plus dans votre liste jusqu'à cette date.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    DatePicker(state = datePickerState, showModeToggle = false)
                    OutlinedTextField(
                        value = rdvCommentaireDraft,
                        onValueChange = { rdvCommentaireDraft = it },
                        placeholder = { Text("Commentaire (optionnel)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = datePickerState.selectedDateMillis != null && !state.isPlanningRdv,
                    onClick = {
                        val millis = datePickerState.selectedDateMillis ?: return@TextButton
                        val date = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
                        showRdvDialog = false
                        vm.planifierRdv(date, rdvCommentaireDraft.ifBlank { null })
                        rdvCommentaireDraft = ""
                    }
                ) { Text("Confirmer", color = MaterialTheme.colorScheme.primary) }
            },
            dismissButton = { TextButton(onClick = { showRdvDialog = false }) { Text("Annuler") } }
        )
    }

    if (showCameraScreen && cameraQueue.isNotEmpty()) {
        CameraCaptureScreen(
            title = cameraDisplayLabel(cameraQueue[cameraQueueIndex], state.dossier?.etat),
            subtitle = if (isExtraVehiclePhotoDocType(cameraQueue[cameraQueueIndex]))
                "Photo ${cameraQueueIndex + 1} — X pour terminer"
            else if (cameraQueue.size > 1) "${cameraQueueIndex + 1} / ${cameraQueue.size}" else null,
            onCapture = { file ->
                val docType = cameraQueue[cameraQueueIndex]
                vm.addPendingPhoto(file, docType)
                when {
                    cameraQueueIndex < cameraQueue.lastIndex -> cameraQueueIndex++
                    isExtraVehiclePhotoDocType(docType) -> {
                        // Photos supplementaires en nombre libre : on enchaine directement sur
                        // une nouvelle prise sans demander de confirmation a chaque photo (les
                        // agents terrain en ajoutent parfois beaucoup) ; l'agent ferme l'ecran
                        // (bouton X) quand il a termine.
                        cameraQueue = cameraQueue + "${extraVehiclePhotoDocTypeForState(state.dossier?.etat)} ${System.currentTimeMillis()}"
                        cameraQueueIndex = cameraQueue.lastIndex
                    }
                    else -> showCameraScreen = false
                }
            },
            onClose = { showCameraScreen = false }
        )
        return
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(state.dossier?.reference ?: "Dossier") },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Retour") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        titleContentColor = MaterialTheme.colorScheme.onPrimary,
                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    actions = {
                        IconButton(onClick = { vm.load() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Rafraîchir", tint = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                )
                if (!isConnected) OfflineBanner()
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                state.dossier == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
                        Text(state.error ?: "Erreur de chargement", color = MaterialTheme.colorScheme.error)
                        Button(onClick = { vm.load() }) { Text("Réessayer") }
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        state.error?.let { ErrorBanner(it) { vm.dismissMessages() } }
                        state.uploadSuccess?.let { SuccessBanner(it) { vm.dismissMessages() } }
                        state.pendingPhotoRetakeRequest?.message?.let { PhotoRetakeBanner(it) }
                        if (!captureAutorisee) {
                            WarningBanner("Phase photos terminée. Pour ajouter des photos, demandez une reprise de photos au bureau.")
                        }

                        DossierInfoCard(
                            dossier = state.dossier!!,
                            onEligiblePourForfaitChange = { vm.setEligiblePourForfait(it) }
                        )
                        AssureCard(dossier = state.dossier!!)
                        VehiculeCard(dossier = state.dossier!!)

                        // En cours/apres reparation : afficher le dernier devis VALIDE (accord
                        // sur devis, version light et consultable) au lieu des pieces des
                        // phases precedentes.
                        if (etat in REPAIR_PHASE_STATES && state.lastValidDevis != null) {
                            DevisLightCard(
                                devis = state.lastValidDevis!!,
                                onViewPdf = { vm.viewDevisPdf(state.lastValidDevis!!) }
                            )
                        }

                        // "En cours de reparation" (ATTENTE_EXPERTISE_SR) : plus de croquis/angles
                        // impose, seulement des photos libres (voir ExtraVehiclePhotosCard
                        // ci-dessous, qui devient alors la seule action de capture disponible).
                        // Idem si une reprise photo est en attente pour la phase courante : les
                        // angles deja valides restent (pas de suppression), seule la capture libre
                        // via "photos supplémentaires" reste proposée tant que la reprise n'est pas
                        // terminée (cf. demande du responsable accord forfait/accord).
                        if (captureAutorisee && etat != "ATTENTE_EXPERTISE_SR" && state.pendingPhotoRetakeRequest == null) {
                            CarDiagramCard(
                                etat = etat,
                                documents = state.documents,
                                pendingPhotos = state.pendingPhotos,
                                onTakePhoto = { docType -> launchCamera(docType) },
                                onViewDocument = { doc -> vm.viewDocument(doc) },
                                onViewPendingPhoto = { file -> vm.viewPendingPhoto(file) }
                            )
                        }

                        // Photos supplementaires (optionnelles) : disponibles a chaque phase
                        // (avant/en cours/apres reparation), filtrees pour ne montrer que celles
                        // de la phase courante.
                        if (captureAutorisee) {
                            ExtraVehiclePhotosCard(
                                etat = etat,
                                documents = state.documents,
                                pendingPhotos = state.pendingPhotos,
                                onTakePhoto = { docType -> launchCamera(docType) },
                                onDeleteDocument = { docId -> vm.deleteDocument(docId) },
                                onRemovePending = { index -> vm.removePendingPhoto(index) },
                                onViewDocument = { doc -> vm.viewDocument(doc) },
                                onViewPendingPhoto = { file -> vm.viewPendingPhoto(file) },
                                retakeInProgress = state.pendingPhotoRetakeRequest != null
                            )
                        }

                        OtherDocumentsCard(
                            etat = etat,
                            documents = state.documents,
                            pendingPhotos = state.pendingPhotos,
                            docTypes = extraDocTypesForEtat(state.dossier!!.etat),
                            onTakePhoto = { docType -> launchCamera(docType) },
                            onDeleteDocument = { docId -> vm.deleteDocument(docId) },
                            onRemovePending = { index -> vm.removePendingPhoto(index) },
                            onViewDocument = { doc -> vm.viewDocument(doc) },
                            onViewPendingPhoto = { file -> vm.viewPendingPhoto(file) },
                            lectureSeule = !captureAutorisee
                        )

                        val nonEnvoyables = state.pendingPhotos.withIndex()
                            .filter { (_, photo) -> !photoEnvoyablePourEtat(photo.docType, etat) }
                        if (nonEnvoyables.isNotEmpty()) {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SectionTitle("Photos non envoyées (${nonEnvoyables.size})")
                                    nonEnvoyables.forEach { (index, photo) ->
                                        PendingPhotoRow(
                                            pending = photo,
                                            onRemove = { vm.removePendingPhoto(index) },
                                            onView = { vm.viewPendingPhoto(photo.file) }
                                        )
                                    }
                                }
                            }
                        }

                        PreviousPhasePhotosCard(
                            etat = etat,
                            documents = state.documents,
                            onViewDocument = { doc -> vm.viewDocument(doc) }
                        )

                        // Angles manquants ou photo fin réparation manquante
                        if (captureAutorisee && !requiredAnglesDone && !hasPending) {
                            val missing = VEHICLE_ANGLES.filter { it.required }
                                .filter { angle -> !isAngleUploadedForState(angle, etat, state.documents) }
                                .joinToString(", ") { it.label }
                            if (missing.isNotEmpty()) WarningBanner("Photos manquantes : $missing")
                        }

                        // Photos en attente → bouton Valider
                        val envoyables = state.pendingPhotos.count { photoEnvoyablePourEtat(it.docType, etat) }
                        if (envoyables > 0) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Default.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                                        Text(
                                            "$envoyables photo(s) en attente d'envoi",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                    Button(
                                        onClick = { vm.validateAndUpload() },
                                        enabled = !state.isUploading
                                    ) {
                                        if (state.isUploading) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                            Spacer(Modifier.width(4.dp))
                                            Text("Envoi...")
                                        } else {
                                            Text("Valider")
                                        }
                                    }
                                }
                            }
                        }

                        // Bouton Réaffecter à un autre agent terrain
                        // Disponible pendant les 3 phases agent terrain : avant/en cours/apres reparation
                        if (etat == "AFFECTATION_AGENT_TERRAIN" || etat == "ATTENTE_EXPERTISE_SR" || etat == "ATTENTE_PHOTO_FIN_REPARATION") {
                            OutlinedButton(
                                onClick = {
                                    vm.loadAgentTerrainUsers()
                                    showReassignDialog = true
                                },
                                enabled = !state.isReassigning,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (state.isReassigning) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Réaffectation...")
                                } else {
                                    Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Réaffecter à un autre agent terrain")
                                }
                            }
                        }

                        // Bouton Fin mission
                        // Disponible uniquement pendant les 3 phases agent terrain (avant/en cours/
                        // apres reparation, meme condition que "Reaffecter" ci-dessus) : une fois le
                        // dossier avance (ex. ATTENTE_COMPLEMENT), le backend refuse de toute facon
                        // l'action (validateMission), donc l'afficher ne ferait que confondre l'agent
                        // qui retrouve un dossier qui ne lui est plus affecte via la recherche.
                        if (etat == "AFFECTATION_AGENT_TERRAIN" || etat == "ATTENTE_EXPERTISE_SR" || etat == "ATTENTE_PHOTO_FIN_REPARATION") {
                            Button(
                                onClick = { showFinMissionDialog = true },
                                enabled = !state.isAdvancing && requiredAnglesDone && !hasPending,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (state.isAdvancing) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                    Spacer(Modifier.width(4.dp))
                                    Text("En cours...")
                                } else {
                                    Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        when {
                                            hasPending -> "Fin mission (validez les photos d'abord)"
                                            !requiredAnglesDone -> "Fin mission (photos obligatoires manquantes)"
                                            else -> "Fin de mission"
                                        }
                                    )
                                }
                            }
                        }

                        // RDV agent terrain (prise de photos) : disponible pendant les memes 3
                        // phases que "Fin de mission" (avant/en cours/apres reparation) - c'est
                        // exactement quand l'agent se deplace chez l'assure. Utilisable a tout
                        // moment, y compris pour reporter un RDV deja fixe (meme le jour meme).
                        if (etat == "AFFECTATION_AGENT_TERRAIN" || etat == "ATTENTE_EXPERTISE_SR" || etat == "ATTENTE_PHOTO_FIN_REPARATION") {
                            val dateRdv = state.dossier?.dateRdv
                            Card {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Default.Event, contentDescription = null)
                                        Text("Rendez-vous", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    }
                                    if (dateRdv != null) {
                                        Text("RDV fixé le $dateRdv.", style = MaterialTheme.typography.bodyMedium)
                                    } else {
                                        Text(
                                            "Si l'assuré est indisponible, fixez un jour de rendez-vous : le dossier sera masqué de votre liste jusqu'à cette date.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { rdvCommentaireDraft = ""; showRdvDialog = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Event, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Reporter visite")
                                    }
                                }
                            }
                        }

                        if (state.dossier?.injoignable == true || state.contactAssureStates.contains(etat)) {
                            ContactAssureCard(
                                dossier = state.dossier,
                                statut = state.contactAssureStatut,
                                commentaireDraft = contactCommentaireDraft,
                                onCommentaireDraftChange = { contactCommentaireDraft = it },
                                justificatifFile = contactJustificatifFile,
                                onPickJustificatif = { contactJustificatifPicker.launch("*/*") },
                                onClearJustificatif = { contactJustificatifFile = null },
                                isLoggingTentativeContact = state.isLoggingTentativeContact,
                                isMarquingInjoignable = state.isMarquingInjoignable,
                                isReprenantContact = state.isReprenantContact,
                                onLogTentativeContact = { resultat ->
                                    vm.logTentativeContact(resultat, contactCommentaireDraft.ifBlank { null }, contactJustificatifFile)
                                    contactCommentaireDraft = ""
                                    contactJustificatifFile = null
                                },
                                onMarquerInjoignable = { vm.marquerInjoignable() },
                                onReprendreContact = { vm.reprendreContact() },
                                onViewDocument = { vm.viewDocument(it) }
                            )
                        }

                        if (state.canCreateReclamation) {
                            OutlinedButton(
                                onClick = { showReclamationDialog = true },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) {
                                Icon(Icons.Default.ReportProblem, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Signaler une réclamation")
                            }
                        }

                        if (showReclamationDialog) {
                            ReclamationDialog(
                                isSaving = state.isCreatingReclamation,
                                responsables = state.responsablesReclamation,
                                onDismiss = { showReclamationDialog = false },
                                onSubmit = { origine, motif, priorite, objet, description, nom, telephone, responsable, dateDecheance ->
                                    vm.createReclamation(origine, motif, priorite, objet, description, nom, telephone, responsable, dateDecheance) {
                                        showReclamationDialog = false
                                    }
                                }
                            )
                        }

                        DossierMessagesCard(
                            messages = state.messages,
                            isLoading = state.isLoadingMessages,
                            isSending = state.isSendingMessage,
                            draft = messageDraft,
                            onDraftChange = { messageDraft = it },
                            onSend = {
                                if (messageDraft.isNotBlank()) {
                                    vm.sendMessage(messageDraft)
                                    messageDraft = ""
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

// --- Reclamation signalee depuis le terrain ---
private val RECLAMATION_ORIGINES = listOf(
    "ASSURE" to "Assuré", "GARAGE" to "Garage", "INTERMEDIAIRE" to "Intermédiaire",
    "ASSURANCE" to "Assurance", "AUTRE" to "Autre"
)
private val RECLAMATION_MOTIFS = listOf(
    "DELAI_TRAITEMENT" to "Délai de traitement", "MONTANT_ACCORD" to "Montant de l'accord",
    "QUALITE_REPARATION" to "Qualité de la réparation", "COMMUNICATION" to "Communication",
    "DOCUMENTS" to "Documents", "COMPORTEMENT" to "Comportement", "AUTRE" to "Autre"
)
private val RECLAMATION_PRIORITES = listOf("NORMALE" to "Normale", "HAUTE" to "Haute", "URGENTE" to "Urgente")

@Composable
private fun ReclamationDialog(
    isSaving: Boolean,
    responsables: List<com.ma.sms.android.data.model.ResponsableChoix>,
    onDismiss: () -> Unit,
    onSubmit: (origine: String, motif: String, priorite: String, objet: String, description: String, nom: String, telephone: String, responsable: String, dateDecheance: String?) -> Unit
) {
    var responsable by remember { mutableStateOf("") }
    // L'agent terrain ne traite pas les reclamations dans l'application : il choisit
    // obligatoirement la personne qui la traitera (pas d'option "Moi-meme").
    var filtreRole by remember { mutableStateOf("") }
    val choixRoles = remember(responsables) {
        listOf("" to "Tous les rôles") + responsables.flatMap { it.roles.orEmpty() }
            .distinctBy { it.code }
            .sortedBy { it.libelle.lowercase() }
            .map { it.code to it.libelle }
    }
    val choixResponsables = remember(responsables, filtreRole) {
        responsables
            .filter { u -> filtreRole.isBlank() || u.roles.orEmpty().any { it.code == filtreRole } }
            .map { it.userId to it.nom }
    }
    var origine by remember { mutableStateOf("ASSURE") }
    var motif by remember { mutableStateOf("DELAI_TRAITEMENT") }
    var priorite by remember { mutableStateOf("NORMALE") }
    var objet by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var nom by remember { mutableStateOf("") }
    var telephone by remember { mutableStateOf("") }
    var dateDecheance by remember { mutableStateOf<java.time.LocalDate?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text("Signaler une réclamation") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReclamationChoice("Origine", RECLAMATION_ORIGINES, origine) { origine = it }
                ReclamationChoice("Motif", RECLAMATION_MOTIFS, motif) { motif = it }
                ReclamationChoice("Rôle", choixRoles, filtreRole) { role ->
                    filtreRole = role
                    // La personne choisie ne doit pas disparaitre de la liste filtree sans le voir.
                    if (responsable.isNotBlank() && responsables.none { u ->
                            u.userId == responsable && (role.isBlank() || u.roles.orEmpty().any { it.code == role })
                        }) {
                        responsable = ""
                    }
                }
                ReclamationChoice("Affecter à *", choixResponsables, responsable) { responsable = it }
                if (responsables.isEmpty()) {
                    Text(
                        "Aucune personne de l'antenne ne peut traiter les réclamations : contactez votre administrateur.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (responsable.isBlank()) {
                    Text("Choisissez la personne qui traitera la réclamation.", style = MaterialTheme.typography.bodySmall)
                }
                Text("Priorité", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RECLAMATION_PRIORITES.forEach { (code, label) ->
                        FilterChip(selected = priorite == code, onClick = { priorite = code }, label = { Text(label) })
                    }
                }
                DateDecheanceField(dateDecheance) { dateDecheance = it }
                OutlinedTextField(
                    value = objet, onValueChange = { objet = it.take(255) },
                    label = { Text("Objet *") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description, onValueChange = { description = it },
                    label = { Text("Description") }, minLines = 3, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = nom, onValueChange = { nom = it.take(200) },
                    label = { Text("Nom du réclamant") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = telephone, onValueChange = { telephone = it.take(50) },
                    label = { Text("Téléphone du réclamant") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(origine, motif, priorite, objet, description, nom, telephone, responsable, dateDecheance?.toString()) },
                enabled = !isSaving && objet.isNotBlank() && responsable.isNotBlank()) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("Enregistrer")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSaving) { Text("Annuler") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDecheanceField(date: java.time.LocalDate?, onChange: (java.time.LocalDate?) -> Unit) {
    var showPicker by remember { mutableStateOf(false) }
    // Un champ en lecture seule consomme l'appui : on l'ecoute pour ouvrir le calendrier.
    val interactions = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    LaunchedEffect(interactions) {
        interactions.interactions.collect {
            if (it is androidx.compose.foundation.interaction.PressInteraction.Release) showPicker = true
        }
    }
    OutlinedTextField(
        value = date?.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) ?: "",
        onValueChange = {},
        readOnly = true,
        singleLine = true,
        label = { Text("Date de déchéance") },
        trailingIcon = {
            if (date != null) {
                IconButton(onClick = { onChange(null) }) {
                    Icon(Icons.Default.Close, contentDescription = "Effacer la date de déchéance")
                }
            } else {
                IconButton(onClick = { showPicker = true }) {
                    Icon(Icons.Default.DateRange, contentDescription = "Choisir la date de déchéance")
                }
            }
        },
        interactionSource = interactions,
        modifier = Modifier.fillMaxWidth()
    )
    if (showPicker) {
        // Le calendrier Material travaille en UTC (minuit) dans les deux sens.
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date?.atStartOfDay(java.time.ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(
                    enabled = pickerState.selectedDateMillis != null,
                    onClick = {
                        pickerState.selectedDateMillis?.let {
                            onChange(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate())
                        }
                        showPicker = false
                    }
                ) { Text("Confirmer") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("Annuler") } }
        ) {
            DatePicker(state = pickerState, showModeToggle = false)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReclamationChoice(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = options.firstOrNull { it.first == selected }?.second ?: "",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (code, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(code); expanded = false })
            }
        }
    }
}

// --- Fil de messages du dossier ---
@Composable
private fun DossierMessagesCard(
    messages: List<DossierMessage>,
    isLoading: Boolean,
    isSending: Boolean,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit
) {
    Card {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Chat, contentDescription = null)
                Text("Messages", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            if (isLoading && messages.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            } else if (messages.isEmpty()) {
                Text(
                    "Aucun message pour ce dossier.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                // Hauteur bornee + defilement interne : avec beaucoup de messages, la carte ne
                // doit pas gonfler indefiniment la page (l'agent devrait sinon scroller longtemps
                // pour atteindre les sections photos en dessous). Se positionne automatiquement
                // sur le dernier message a chaque chargement/nouvel envoi.
                val listState = rememberLazyListState()
                LaunchedEffect(messages.size) {
                    if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(messages, key = { it.id }) { msg ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(msg.message ?: "", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    formatMessageDate(msg.createdAt),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Écrire un message...") },
                    singleLine = true
                )
                IconButton(onClick = onSend, enabled = !isSending && draft.isNotBlank()) {
                    if (isSending) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Send, contentDescription = "Envoyer")
                    }
                }
            }
        }
    }
}

// --- Contact assuré (relance téléphonique avant prise de photos) ---
@Composable
private fun ContactAssureCard(
    dossier: Dossier?,
    statut: ContactAssureStatut?,
    commentaireDraft: String,
    onCommentaireDraftChange: (String) -> Unit,
    justificatifFile: File?,
    onPickJustificatif: () -> Unit,
    onClearJustificatif: () -> Unit,
    isLoggingTentativeContact: Boolean,
    isMarquingInjoignable: Boolean,
    isReprenantContact: Boolean,
    onLogTentativeContact: (String) -> Unit,
    onMarquerInjoignable: () -> Unit,
    onReprendreContact: () -> Unit,
    onViewDocument: (com.ma.sms.android.data.model.DocumentSinistre) -> Unit
) {
    if (dossier == null) return
    Card {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Call, contentDescription = null)
                Text("Contact assuré", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            if (dossier.injoignable) {
                WarningBanner(
                    "Assuré injoignable depuis le ${formatMessageDate(dossier.dateInjoignable)}. " +
                        "L'intermédiaire a été informé et doit nous prévenir une fois l'assuré recontacté."
                )
                Button(
                    onClick = onReprendreContact,
                    enabled = !isReprenantContact,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isReprenantContact) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(4.dp))
                        Text("En cours...")
                    } else {
                        Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Assuré recontacté")
                    }
                }
            } else {
                if (statut != null) {
                    Text(
                        "Jours de tentatives sans réponse : ${statut.nombreJoursSansReponse} / ${statut.nombreRelanceRequis}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = commentaireDraft,
                        onValueChange = onCommentaireDraftChange,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Commentaire (optionnel)") },
                        singleLine = true
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onPickJustificatif, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            justificatifFile?.name ?: "Ajouter une pièce justificative",
                            maxLines = 1
                        )
                    }
                    if (justificatifFile != null) {
                        IconButton(onClick = onClearJustificatif) {
                            Icon(Icons.Default.Close, contentDescription = "Retirer la pièce jointe", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onLogTentativeContact("SANS_REPONSE") },
                        enabled = !isLoggingTentativeContact,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sans réponse")
                    }
                }

                Button(
                    onClick = onMarquerInjoignable,
                    enabled = statut?.peutMarquerInjoignable == true && !isMarquingInjoignable,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    if (isMarquingInjoignable) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onError)
                        Spacer(Modifier.width(4.dp))
                        Text("En cours...")
                    } else {
                        Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Marquer injoignable")
                    }
                }
                if (statut != null && !statut.peutMarquerInjoignable) {
                    Text(
                        "Nécessite ${statut.nombreRelanceRequis} jours calendaires de tentatives sans réponse.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val tentatives = dossier.tentativesContact
            if (!tentatives.isNullOrEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    tentatives.forEach { t ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "${formatMessageDate(t.date)} — ${if (t.resultat == "REPONDU") "Répondu" else "Sans réponse"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                if (!t.commentaire.isNullOrBlank()) {
                                    Text(t.commentaire, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                t.document?.let { doc ->
                                    TextButton(onClick = { onViewDocument(doc) }, contentPadding = PaddingValues(0.dp)) {
                                        Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            doc.originalFileName ?: doc.fileName ?: "Pièce jointe",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatMessageDate(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return try {
        val parsed = java.time.LocalDateTime.parse(raw.take(19))
        parsed.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
    } catch (e: Exception) {
        raw
    }
}

// Copie le contenu d'un Uri picke (galerie/fichiers, content provider) dans un fichier cache
// local : l'upload multipart a besoin d'un java.io.File, pas d'un Uri de content provider.
private fun copyUriToCacheFile(context: android.content.Context, uri: Uri): File? {
    return try {
        val mimeType = context.contentResolver.getType(uri)
        val extension = mimeType?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        val fileName = "justificatif_${System.currentTimeMillis()}" + (extension?.let { ".$it" } ?: "")
        val dest = File(context.cacheDir, fileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        dest
    } catch (e: Exception) {
        null
    }
}

// --- Card photos véhicule ---
@Composable
private fun VehiclePhotosCard(
    documents: List<DocumentSinistre>,
    pendingPhotos: List<PendingPhoto>,
    onTakePhoto: (String) -> Unit,
    onRemovePending: (Int) -> Unit
) {
    val doneCount = VEHICLE_ANGLES.filter { it.required }.count { angle ->
        documents.any { doc -> doc.type == angleDocType(angle) }
    }
    val totalRequired = VEHICLE_ANGLES.count { it.required }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                SectionTitle("Photos véhicule")
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (doneCount == totalRequired) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        "$doneCount / $totalRequired",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (doneCount == totalRequired) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            VEHICLE_ANGLES.forEach { angle ->
                val docType = angleDocType(angle)
                val isUploaded = documents.any { it.type == docType }
                val pendingIndex = pendingPhotos.indexOfFirst { it.docType == docType }
                val isPending = pendingIndex >= 0

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Indicateur état
                    Icon(
                        imageVector = when {
                            isUploaded -> Icons.Default.CheckCircle
                            isPending  -> Icons.Default.CloudUpload
                            else       -> Icons.Default.RadioButtonUnchecked
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = when {
                            isUploaded -> MaterialTheme.colorScheme.primary
                            isPending  -> MaterialTheme.colorScheme.secondary
                            angle.required -> MaterialTheme.colorScheme.error
                            else       -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )

                    // Miniature si en attente
                    if (isPending) {
                        Image(
                            painter = rememberAsyncImagePainter(pendingPhotos[pendingIndex].file),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = angle.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (angle.required) FontWeight.Medium else FontWeight.Normal
                        )
                        Text(
                            text = when {
                                isUploaded -> "Envoyée"
                                isPending  -> "En attente d'envoi"
                                angle.required -> "Obligatoire"
                                else -> "Optionnel"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                isUploaded -> MaterialTheme.colorScheme.primary
                                isPending  -> MaterialTheme.colorScheme.secondary
                                angle.required -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    // Supprimer si en attente
                    if (isPending) {
                        IconButton(onClick = { onRemovePending(pendingIndex) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Supprimer", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }

                    // Caméra
                    IconButton(onClick = { onTakePhoto(docType) }) {
                        Icon(
                            imageVector = if (isUploaded || isPending) Icons.Default.AddAPhoto else Icons.Default.CameraAlt,
                            contentDescription = "Prendre photo",
                            tint = if (isUploaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (angle != VEHICLE_ANGLES.last()) HorizontalDivider(thickness = 0.5.dp)
            }
        }
    }
}

// --- Card photos supplémentaires véhicule ---
// Publique (pas private) : reutilisee telle quelle par l'ecran de contribution photo
// (ui/search/DossierContributeScreen.kt) pour un agent non assigne au dossier.
@Composable
fun ExtraVehiclePhotosCard(
    etat: String?,
    documents: List<DocumentSinistre>,
    pendingPhotos: List<PendingPhoto>,
    onTakePhoto: (String) -> Unit,
    onDeleteDocument: (Long) -> Unit,
    onRemovePending: (Int) -> Unit,
    onViewDocument: (DocumentSinistre) -> Unit = {},
    onViewPendingPhoto: (File) -> Unit = {},
    // Reprise de photo en cours pour cette phase : les photos deja envoyees existaient avant la
    // demande de reprise, elles ne doivent plus pouvoir etre supprimees (consultation uniquement),
    // seules les nouvelles captures pas encore envoyees (pendingExtras) restent supprimables.
    retakeInProgress: Boolean = false
) {
    val currentExtraDocType = extraVehiclePhotoDocTypeForState(etat)
    // Ne montrer que les photos supplementaires de la phase courante (pas celles des phases
    // precedentes : avant reparation, en cours de reparation, apres reparation sont distinctes).
    val uploadedExtras = documents.filter { isExtraVehiclePhotoDocType(it.type) && resolveAgentTerrainPhaseForDocType(it.type) == etat }
    val pendingExtras = pendingPhotos.mapIndexedNotNull { i, p ->
        if (isExtraVehiclePhotoDocType(p.docType)) Pair(i, p) else null
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionTitle("Photos supplémentaires")
                OutlinedButton(
                    onClick = { onTakePhoto("$currentExtraDocType ${System.currentTimeMillis()}") },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ajouter", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (uploadedExtras.isEmpty() && pendingExtras.isEmpty()) {
                Text(
                    "Appuyez sur Ajouter pour prendre des photos supplémentaires (optionnel).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            pendingExtras.forEachIndexed { i, (index, pending) ->
                if (i > 0 || uploadedExtras.isNotEmpty()) HorizontalDivider(thickness = 0.5.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onViewPendingPhoto(pending.file) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = rememberAsyncImagePainter(pending.file),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Photo supplémentaire ${uploadedExtras.size + i + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text("En attente d'envoi · appuyez pour vérifier", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    IconButton(onClick = { onViewPendingPhoto(pending.file) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Visibility, contentDescription = "Consulter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { onRemovePending(index) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Supprimer", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    }
                }
            }

            uploadedExtras.forEachIndexed { i, doc ->
                if (i > 0) HorizontalDivider(thickness = 0.5.dp)
                val isLocked = isDocTypeLockedForState(doc.type, etat) || retakeInProgress
                var showConfirm by remember { mutableStateOf(false) }
                if (showConfirm) {
                    AlertDialog(
                        onDismissRequest = { showConfirm = false },
                        title = { Text("Supprimer") },
                        text = { Text("Supprimer la photo supplémentaire ${i + 1} ?") },
                        confirmButton = {
                            TextButton(onClick = { showConfirm = false; doc.id?.let { onDeleteDocument(it) } }) {
                                Text("Supprimer", color = MaterialTheme.colorScheme.error)
                            }
                        },
                        dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("Annuler") } }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onViewDocument(doc) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Photo supplémentaire ${i + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        doc.originalFileName?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isLocked) {
                            val lockedReason = if (retakeInProgress) "Photo déjà envoyée : consultable uniquement" else "Phase terminée : consultable uniquement"
                            Text(lockedReason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                    IconButton(onClick = { onViewDocument(doc) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Visibility, contentDescription = "Consulter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    if (isLocked) {
                        Icon(Icons.Default.Lock, contentDescription = "Verrouillée", tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp).padding(end = 6.dp))
                    } else {
                        IconButton(onClick = { showConfirm = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Supprimer", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

// --- Card photos des etapes precedentes (consultation uniquement) ---
// Repliee par defaut : regroupe, par phase, les photos deja prises lors des etapes agent terrain
// anterieures a l'etat courant (avant/en cours/apres reparation), qui restent sinon invisibles
// une fois la phase suivante commencee (cf. isDocTypeLockedForState).
@Composable
private fun PreviousPhasePhotosCard(
    etat: String?,
    documents: List<DocumentSinistre>,
    onViewDocument: (DocumentSinistre) -> Unit
) {
    val phaseGroups = previousAgentTerrainPhases(etat).mapNotNull { phase ->
        val docs = documents.filter { resolveAgentTerrainPhaseForDocType(it.type) == phase }
        if (docs.isEmpty()) null else phase to docs
    }
    if (phaseGroups.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    val totalCount = phaseGroups.sumOf { it.second.size }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    SectionTitle("Photos des étapes précédentes ($totalCount)")
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Réduire" else "Développer"
                )
            }

            if (expanded) {
                phaseGroups.forEach { (phase, docs) ->
                    Text(
                        AGENT_TERRAIN_PHASE_LABELS[phase] ?: phase,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    docs.forEachIndexed { i, doc ->
                        if (i > 0) HorizontalDivider(thickness = 0.5.dp)
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onViewDocument(doc) }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(doc.type ?: "Photo", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                doc.originalFileName?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(onClick = { onViewDocument(doc) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Visibility, contentDescription = "Consulter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- Card autres documents ---
// Publique (pas private) : reutilisee par ui/express/DossierExpressScreen.kt.
@Composable
fun OtherDocumentsCard(
    etat: String?,
    documents: List<DocumentSinistre>,
    pendingPhotos: List<PendingPhoto>,
    docTypes: List<String>,
    onTakePhoto: (String) -> Unit,
    onDeleteDocument: (Long) -> Unit,
    onRemovePending: (Int) -> Unit,
    onViewDocument: (DocumentSinistre) -> Unit,
    onViewPendingPhoto: (File) -> Unit = {},
    // Hors phase agent terrain : pieces consultables seulement, aucune capture ni suppression.
    lectureSeule: Boolean = false
) {
    val isRepairPhase = etat in REPAIR_PHASE_STATES
    val uploadedOtherDocs = documents.filter { doc ->
        VEHICLE_ANGLES.none { angle -> doc.type == angleDocType(angle) } &&
        !isExtraVehiclePhotoDocType(doc.type) &&
        // En cours/apres reparation : seules Carte grise et Attestation assurance restent
        // affichees, les autres pieces des phases precedentes (permis, CIN, garantie,
        // justificatifs, factures) sont masquees.
        (!isRepairPhase || doc.type?.trim() in CONSULTABLE_ONLY_DOC_TYPES_DURING_REPAIR)
    }
    val pendingOtherPhotos = pendingPhotos.mapIndexedNotNull { index, p ->
        if (VEHICLE_ANGLES.none { angle -> p.docType == angleDocType(angle) } &&
            !isExtraVehiclePhotoDocType(p.docType)) Pair(index, p) else null
    }
    if (lectureSeule) {
        val pieces = uploadedOtherDocs.filter { resolveAgentTerrainPhaseForDocType(it.type) == null }
        if (pieces.isEmpty()) return
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionTitle("Autres documents")
                pieces.forEach { doc ->
                    DocumentRow(doc = doc, isLocked = true, onDelete = {}, onView = { onViewDocument(doc) })
                }
            }
        }
        return
    }
    var showJustificatifDialog by remember { mutableStateOf(false) }

    if (showJustificatifDialog) {
        AlertDialog(
            onDismissRequest = { showJustificatifDialog = false },
            title = { Text("Type de justificatif") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    JUSTIFICATIF_SUBTYPES.forEach { subtype ->
                        TextButton(
                            onClick = { showJustificatifDialog = false; onTakePhoto(subtype) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(subtype, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showJustificatifDialog = false }) { Text("Annuler") }
            }
        )
    }

    // Pieces (deja envoyees ou en attente) rattachees a un docType donne, affichees directement
    // sous son bouton pour que chaque piece jointe soit clairement associee a son type.
    @Composable
    fun AttachmentsFor(types: List<String>) {
        val matchingPending = pendingOtherPhotos.filter { (_, p) -> p.docType in types }
        val matchingUploaded = uploadedOtherDocs.filter { it.type?.trim() in types }
        if (matchingPending.isEmpty() && matchingUploaded.isEmpty()) return
        Column(modifier = Modifier.padding(start = 20.dp, top = 2.dp, bottom = 4.dp)) {
            matchingPending.forEach { (index, pending) ->
                PendingPhotoRow(
                    pending = pending,
                    onRemove = { onRemovePending(index) },
                    onView = { onViewPendingPhoto(pending.file) }
                )
            }
            matchingUploaded.forEach { doc ->
                DocumentRow(
                    doc = doc,
                    isLocked = isDocTypeLockedForState(doc.type, etat),
                    onDelete = { doc.id?.let { onDeleteDocument(it) } },
                    onView = { onViewDocument(doc) }
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SectionTitle("Autres documents")
            Spacer(Modifier.height(4.dp))

            docTypes.forEach { docType ->
                OutlinedButton(
                    onClick = { onTakePhoto(docType) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(docType, style = MaterialTheme.typography.bodySmall)
                }
                AttachmentsFor(listOf(docType))
            }

            // Bouton Justificatif avec sélection de sous-type (pas de nouveau justificatif
            // en cours/apres reparation : seules Carte grise et Assurance restent visibles).
            if (!isRepairPhase) {
                OutlinedButton(
                    onClick = { showJustificatifDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Justificatif", style = MaterialTheme.typography.bodySmall)
                }
                AttachmentsFor(JUSTIFICATIF_SUBTYPES)
            }

            // Pieces dont le type ne correspond a aucun bouton actuellement propose (ex: un
            // type de facture non disponible dans cette phase) : on ne les cache pas.
            val groupedTypes = (docTypes + JUSTIFICATIF_SUBTYPES).toSet()
            val leftoverPending = pendingOtherPhotos.filter { (_, p) -> p.docType !in groupedTypes }
            val leftoverUploaded = uploadedOtherDocs.filter { it.type?.trim() !in groupedTypes }
            if (leftoverPending.isNotEmpty() || leftoverUploaded.isNotEmpty()) {
                HorizontalDivider()
                leftoverPending.forEach { (index, pending) ->
                    PendingPhotoRow(
                        pending = pending,
                        onRemove = { onRemovePending(index) },
                        onView = { onViewPendingPhoto(pending.file) }
                    )
                }
                leftoverUploaded.forEach { doc ->
                    DocumentRow(
                        doc = doc,
                        isLocked = isDocTypeLockedForState(doc.type, etat),
                        onDelete = { doc.id?.let { onDeleteDocument(it) } },
                        onView = { onViewDocument(doc) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PendingPhotoRow(pending: PendingPhoto, onRemove: () -> Unit, onView: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onView).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Image(
            painter = rememberAsyncImagePainter(pending.file),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                if (isExtraVehiclePhotoDocType(pending.docType)) "Photo supplémentaire" else pending.docType,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            Text("En attente d'envoi · appuyez pour vérifier", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
        }
        IconButton(onClick = onView, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Visibility, contentDescription = "Consulter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.DeleteOutline, contentDescription = "Supprimer", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DossierInfoCard(dossier: Dossier, onEligiblePourForfaitChange: ((Boolean) -> Unit)? = null) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Informations dossier")
            InfoRow("Référence", dossier.reference)
            InfoRow("Référence assurance", dossier.referenceAssurance)
            InfoRow("État", formatEtat(dossier.etat))
            InfoRow("Type mission", dossier.typeMission)
            InfoRow("Date sinistre", dossier.dateSurvenance)
            InfoRow("Ville expertise", dossier.villeExpertise)
            InfoRow("Ville sinistre", dossier.villeSinistre)
            InfoRow("Assurance", dossier.assurance?.nom)
            // Modifiable uniquement a l'etat AFFECTATION_AGENT_TERRAIN (pilote le routage
            // EN_ATTENTE_ACCORD_FORFAIT vs EN_ATTENTE_ACCORD a la fin de cette phase).
            if (dossier.etat == "AFFECTATION_AGENT_TERRAIN" && onEligiblePourForfaitChange != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = dossier.eligiblePourForfait == true,
                        onCheckedChange = onEligiblePourForfaitChange
                    )
                    Text("Éligible pour forfait", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun AssureCard(dossier: Dossier) {
    val assure = dossier.assure ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Assuré")
            InfoRow("Nom", listOfNotNull(assure.nom, assure.prenom).joinToString(" ").ifBlank { null })
            PhoneInfoRow("Téléphone", assure.telephone)
            InfoRow("Email", assure.email)
            InfoRow("Adresse", assure.adresse)
        }
    }
}

@Composable
private fun VehiculeCard(dossier: Dossier) {
    val v = dossier.vehiculeAssure ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Véhicule assuré")
            InfoRow("Immatriculation", v.immatriculation)
            InfoRow("Marque", v.marque)
            InfoRow("Modèle", v.modele)
            InfoRow("Usage", v.usage)
            InfoRow("Adresse véhicule", v.adresse)
        }
    }
}

@Composable
private fun DocumentRow(doc: DocumentSinistre, isLocked: Boolean = false, onDelete: () -> Unit, onView: () -> Unit = {}) {
    var showConfirm by remember { mutableStateOf(false) }
    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Supprimer") },
            text = { Text("Supprimer « ${doc.originalFileName ?: doc.fileName} » ?") },
            confirmButton = {
                TextButton(onClick = { showConfirm = false; onDelete() }) {
                    Text("Supprimer", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("Annuler") } }
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onView).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            if (doc.contentType?.startsWith("image") == true) Icons.Default.Image else Icons.Default.AttachFile,
            contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(doc.originalFileName ?: doc.fileName ?: "-", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            doc.type?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (isLocked) {
                Text("Phase terminée : consultable uniquement", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        }
        IconButton(onClick = onView, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Visibility, contentDescription = "Consulter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
        if (isLocked) {
            Icon(Icons.Default.Lock, contentDescription = "Verrouillé", tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp).padding(end = 6.dp))
        } else {
            IconButton(onClick = { showConfirm = true }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Supprimer", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun WarningBanner(message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

// Numero de telephone de l'assure : bouton d'appel direct (ACTION_DIAL, pre-remplit le
// numero dans l'app telephone native sans demander la permission CALL_PHONE) a cote de la
// valeur, au lieu d'un simple affichage texte.
@Composable
private fun PhoneInfoRow(label: String, phone: String?) {
    if (phone.isNullOrBlank()) return
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Row(modifier = Modifier.weight(1.5f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            Text(phone, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            IconButton(
                onClick = {
                    val intent = android.content.Intent(android.content.Intent.ACTION_DIAL).apply {
                        data = android.net.Uri.parse("tel:$phone")
                    }
                    context.startActivity(intent)
                },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(Icons.Default.Call, contentDescription = "Appeler", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1.5f))
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(8.dp))
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Fermer", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun SuccessBanner(message: String, onDismiss: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(8.dp))
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Fermer", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

// Bandeau affiche a l'agent terrain quand le responsable accord forfait/accord a demande une
// reprise de prise de photo (angle manquant, photo floue...) : visible sur les 3 phases agent
// terrain, pas seulement "avant reparation". Purement informatif (pas de bouton de fermeture) :
// l'agent doit garder le message sous les yeux tant que la reprise n'est pas terminee.
@Composable
private fun PhotoRetakeBanner(message: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CameraAlt, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(8.dp))
            // Le message (toujours genere automatiquement cote backend, cf.
            // DossierService.demanderRepriseDossierPhotos) contient deja "Reprise de photo
            // demandee (<phase>)." : un titre fixe reprenant la meme phrase au-dessus faisait
            // doublon ("Reprise de photo demandee" + "Reprise de photo demandee (apres
            // reparation)."). On affiche donc uniquement ce message, en gras.
            Text(
                message,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

private fun formatEtat(etat: String?): String = when (etat) {
    "AFFECTATION_AGENT_TERRAIN" -> "Mission terrain"
    "ATTENTE_EXPERTISE_SR" -> "Expertise SR"
    "ATTENTE_PHOTO_FIN_REPARATION" -> "Photos fin réparation"
    "FACTURE_MANQUANTE" -> "Facture manquante"
    else -> libelleEtat(etat)
}

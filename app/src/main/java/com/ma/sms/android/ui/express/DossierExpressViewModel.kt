package com.ma.sms.android.ui.express

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ma.sms.android.data.local.PendingUpload
import com.ma.sms.android.data.model.AccordForfait
import com.ma.sms.android.data.model.Assurance
import com.ma.sms.android.data.model.Assure
import com.ma.sms.android.data.model.Dossier
import com.ma.sms.android.data.model.DossierExpressCreateRequest
import com.ma.sms.android.data.model.DocumentSinistre
import com.ma.sms.android.data.model.Intermediaire
import com.ma.sms.android.data.model.Vehicule
import com.ma.sms.android.data.repository.DossierRepository
import com.ma.sms.android.ui.detail.FileToOpen
import com.ma.sms.android.ui.detail.PendingPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

private const val MAX_CONCURRENT_PHOTO_UPLOADS = 4
private const val MAX_ADVANCE_STATE_ITERATIONS = 10

// --- Types de documents obligatoires avant de pouvoir proposer un forfait (cf. contrat backend) ---
// Photos vehicules : desormais gerees via le vrai diagramme (CarDiagramCard, VEHICLE_ANGLES,
// allRequiredAnglesDoneForState), donc plus de constante de type generique ici.
const val DOC_TYPE_CARTE_GRISE = "Carte grise"
const val DOC_TYPE_ATTESTATION_ASSURANCE = "Attestation assurance"
const val DOC_TYPE_GARANTIE = "Garantie"

val JUSTIFICATIF_TYPES = listOf(
    "Déclaration sur l'honneur",
    "Constat amiable",
    "Déclaration des autorités de sécurité",
    "Déclaration des autorités de sécurité - PV",
    "Déclaration des autorités de sécurité - Récépissé"
)
const val DEFAULT_JUSTIFICATIF_TYPE = "Déclaration sur l'honneur"

val EXPRESS_STATES_BEFORE_FORFAIT = setOf(
    "BROUILLON",
    "EN_ATTENTE_AFFECTATION"
)

data class DossierExpressUiState(
    // Etape A : formulaire assure / vehicule / assurance
    val nom: String = "",
    val prenom: String = "",
    val telephone: String = "",
    val email: String = "",
    val intermediaire: String = "",
    val immatriculation: String = "",
    val marque: String = "",
    val modele: String = "",
    val numeroChassis: String = "",
    val assurances: List<Assurance> = emptyList(),
    val isLoadingAssurances: Boolean = false,
    val selectedAssuranceId: Long? = null,
    val intermediaires: List<Intermediaire> = emptyList(),
    val isLoadingIntermediaires: Boolean = false,
    val justificatifType: String = DEFAULT_JUSTIFICATIF_TYPE,

    // Etape B : documents (photos en attente d'envoi + deja envoyes une fois le dossier cree)
    val pendingPhotos: List<PendingPhoto> = emptyList(),
    val documents: List<DocumentSinistre> = emptyList(),

    // Dossier cree/en cours (source de verite une fois la creation faite)
    val dossier: Dossier? = null,

    val isSaving: Boolean = false,
    val error: String? = null,
    val statusMessage: String? = null,
    val fileToOpen: FileToOpen? = null,
    val isDownloading: Boolean = false,

    // Etape C : proposition de forfait. Bascule locale (pas derivee de l'etat backend) : dans
    // TRAITEMENT_DOSSIER_EXPRESS, mission terrain et forfait partagent le meme etat, donc c'est
    // ce flag qui decide quelle section afficher, une fois les pieces requises televersees
    // (voir requiredExpressDocumentsUploaded dans DossierExpressScreen.kt).
    val showForfaitSection: Boolean = false,
    val montantForfait: String = "",
    val reponseAssureForfait: Boolean? = null,
    val motifRejetForfait: String = "",
    val isSubmittingForfait: Boolean = false,
    val forfaitResult: String? = null,

    // Bascule locale (pas derivee de l'etat backend) : permet a l'agent de revenir editer
    // assure/vehicule a tout moment avant "Fin de mission", meme une fois le dossier passe
    // en TRAITEMENT_DOSSIER_EXPRESS (voir PhotosAvantReparationSection / AssureVehiculeFormSection).
    val showAssureVehiculeForm: Boolean = false,

    // Bascule locale : avant meme la creation du dossier, l'agent commence par prendre des photos
    // (dont la carte grise) en local (pendingPhotos), sans avoir rien saisi. Une fois qu'il clique
    // "Continuer", on passe au formulaire assure/vehicule (qui cree le dossier et televerse ces
    // photos en attente d'un coup), pour que l'extraction IA carte grise soit deja disponible.
    val hasCompletedInitialPhotos: Boolean = false,

    // Extraction IA (vision) des champs vehicule depuis la carte grise deja televersee.
    val isExtractingVehicule: Boolean = false,

    // Chargement d'un dossier Express deja cree (repris depuis la liste des dossiers, cf.
    // existingDossierId) : tant que c'est en cours, on n'affiche ni le formulaire de creation
    // vide ni les photos, pour eviter un flash incoherent avant que dossier/documents/champs
    // ne soient effectivement charges.
    val isLoadingExisting: Boolean = false
)

class DossierExpressViewModel(
    private val repository: DossierRepository,
    private val agentTerrainUserId: String?,
    private val existingDossierId: Long? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(DossierExpressUiState())
    val uiState: StateFlow<DossierExpressUiState> = _uiState

    private val _finished = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val finished: SharedFlow<Unit> = _finished

    // Dernier instantane Room observe une fois le dossier cree (id connu). Avant creation, aucune
    // ligne Room n'existe pour ces photos (pas de dossierId a rattacher) : state.pendingPhotos
    // reste alors une simple liste en memoire, comme avant — creation de dossier hors scope de la
    // durabilite offline pour cette passe (cf. contraintes), transferee vers la file Room des que
    // le dossier existe (voir saveProgress()).
    private var pendingUploads: List<PendingUpload> = emptyList()
    private var pendingUploadsJob: Job? = null

    init {
        loadAssurances()
        loadIntermediaires()
        if (existingDossierId != null) {
            loadExistingDossier(existingDossierId)
        }
    }

    private fun startObservingPendingUploads(dossierId: Long) {
        pendingUploadsJob?.cancel()
        pendingUploadsJob = viewModelScope.launch {
            repository.observePendingUploads(dossierId).collect { uploads ->
                pendingUploads = uploads
                _uiState.value = _uiState.value.copy(
                    pendingPhotos = uploads.map { PendingPhoto(File(it.localFilePath), it.documentType) }
                )
            }
        }
    }

    /**
     * Reprend un dossier Express deja cree (ex: l'agent a quitte l'app puis rouvert le dossier
     * depuis la liste) : recharge le dossier + ses documents et repeuple tous les champs du
     * formulaire assure/vehicule depuis les donnees deja enregistrees, pour que "Modifier
     * assure / vehicule" et la section photos redeviennent accessibles comme avant.
     */
    private fun loadExistingDossier(dossierId: Long) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingExisting = true, error = null)
            val dossierResult = repository.getDossier(dossierId)
            // Hors ligne (ou reseau indisponible) : repli sur la derniere version connue en cache,
            // pour que l'agent puisse continuer a prendre des photos sur un dossier deja vu.
            val dossier = dossierResult.getOrNull() ?: repository.getCachedDossier(dossierId)
            if (dossier == null) {
                // Diagnostic temporaire : affiche l'etat du cache pour comprendre pourquoi le repli
                // hors ligne echoue (a retirer une fois le bug identifie).
                val debug = repository.debugCacheSnapshot(dossierId)
                _uiState.value = _uiState.value.copy(
                    isLoadingExisting = false,
                    error = (dossierResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: "Impossible de charger le dossier.") + " [$debug]"
                )
                return@launch
            }
            val documents = repository.getDocuments(dossierId).getOrDefault(emptyList())
            startObservingPendingUploads(dossierId)
            val assure = dossier.assure
            val vehicule = dossier.vehiculeAssure
            _uiState.value = _uiState.value.copy(
                isLoadingExisting = false,
                dossier = dossier,
                documents = documents,
                error = if (dossierResult.isFailure) "Hors ligne — données peut-être non à jour." else null,
                nom = assure?.nom.orEmpty(),
                prenom = assure?.prenom.orEmpty(),
                telephone = assure?.telephone.orEmpty(),
                email = assure?.email.orEmpty(),
                intermediaire = assure?.intermediaire.orEmpty(),
                selectedAssuranceId = dossier.assurance?.id,
                immatriculation = vehicule?.immatriculation.orEmpty(),
                marque = vehicule?.marque.orEmpty(),
                modele = vehicule?.modele.orEmpty(),
                numeroChassis = vehicule?.numeroChassis.orEmpty()
            )
        }
    }

    fun loadAssurances() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingAssurances = true)
            repository.listAssurances()
                .onSuccess { list ->
                    _uiState.value = _uiState.value.copy(assurances = list, isLoadingAssurances = false)
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        isLoadingAssurances = false,
                        error = "Impossible de charger la liste des assurances."
                    )
                }
        }
    }

    fun loadIntermediaires() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingIntermediaires = true)
            repository.listIntermediaires()
                .onSuccess { list ->
                    _uiState.value = _uiState.value.copy(intermediaires = list, isLoadingIntermediaires = false)
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        isLoadingIntermediaires = false,
                        error = "Impossible de charger la liste des intermédiaires."
                    )
                }
        }
    }

    // --- Champs du formulaire ---
    fun updateNom(v: String) { _uiState.value = _uiState.value.copy(nom = v) }
    fun updatePrenom(v: String) { _uiState.value = _uiState.value.copy(prenom = v) }
    fun updateTelephone(v: String) { _uiState.value = _uiState.value.copy(telephone = v) }
    fun updateEmail(v: String) { _uiState.value = _uiState.value.copy(email = v) }
    fun updateIntermediaire(v: String) { _uiState.value = _uiState.value.copy(intermediaire = v) }
    fun updateImmatriculation(v: String) { _uiState.value = _uiState.value.copy(immatriculation = v) }
    fun updateMarque(v: String) { _uiState.value = _uiState.value.copy(marque = v) }
    fun updateModele(v: String) { _uiState.value = _uiState.value.copy(modele = v) }
    fun updateNumeroChassis(v: String) { _uiState.value = _uiState.value.copy(numeroChassis = v) }
    fun selectAssurance(id: Long) { _uiState.value = _uiState.value.copy(selectedAssuranceId = id) }
    fun selectJustificatifType(type: String) { _uiState.value = _uiState.value.copy(justificatifType = type) }
    fun updateMontantForfait(v: String) { _uiState.value = _uiState.value.copy(montantForfait = v) }
    fun selectReponseAssureForfait(accepted: Boolean) { _uiState.value = _uiState.value.copy(reponseAssureForfait = accepted) }
    fun updateMotifRejetForfait(v: String) { _uiState.value = _uiState.value.copy(motifRejetForfait = v) }
    fun continueToForfait() { _uiState.value = _uiState.value.copy(showForfaitSection = true) }
    fun backToDocuments() { _uiState.value = _uiState.value.copy(showForfaitSection = false) }
    fun editAssureVehicule() { _uiState.value = _uiState.value.copy(showAssureVehiculeForm = true) }
    fun backToPhotosFromForm() { _uiState.value = _uiState.value.copy(showAssureVehiculeForm = false) }
    fun continueFromInitialPhotos() { _uiState.value = _uiState.value.copy(hasCompletedInitialPhotos = true) }
    fun backToInitialPhotos() { _uiState.value = _uiState.value.copy(hasCompletedInitialPhotos = false) }

    // Avant creation du dossier (dossierId inconnu, pas de ligne Room possible) : file d'attente
    // locale non durable, comme avant. Des que le dossier existe, chaque nouvelle photo passe par
    // la file Room durable (queuePendingUpload), exactement comme DossierDetailViewModel.
    fun addPendingPhoto(file: File, docType: String) {
        val dossierId = _uiState.value.dossier?.id
        if (dossierId == null) {
            val current = _uiState.value.pendingPhotos.toMutableList()
            current.add(PendingPhoto(file, docType))
            _uiState.value = _uiState.value.copy(pendingPhotos = current)
        } else {
            viewModelScope.launch { repository.queuePendingUpload(dossierId, file, docType) }
        }
    }

    fun removePendingPhoto(index: Int) {
        val dossierId = _uiState.value.dossier?.id
        if (dossierId == null) {
            val current = _uiState.value.pendingPhotos.toMutableList()
            current.getOrNull(index)?.file?.delete()
            current.removeAt(index)
            _uiState.value = _uiState.value.copy(pendingPhotos = current)
        } else {
            val upload = pendingUploads.getOrNull(index) ?: return
            viewModelScope.launch {
                File(upload.localFilePath).delete()
                repository.deletePendingUpload(upload.id)
            }
        }
    }

    /**
     * "Extraire depuis la carte grise" : lit la carte grise deja televersee sur le dossier via
     * l'IA (vision) et pre-remplit les champs vehicule encore vides du formulaire. Ne remplace
     * jamais un champ deja saisi par l'agent (pre-remplissage non destructif, cf. web).
     */
    fun extractFromCarteGrise() {
        val dossierId = _uiState.value.dossier?.id ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isExtractingVehicule = true, error = null, statusMessage = null)
            repository.extractVehiculeFromCarteGrise(dossierId)
                .onSuccess { extraction ->
                    val current = _uiState.value
                    _uiState.value = current.copy(
                        isExtractingVehicule = false,
                        immatriculation = current.immatriculation.ifBlank { extraction.immatriculation.orEmpty() },
                        marque = current.marque.ifBlank { extraction.marque.orEmpty() },
                        modele = current.modele.ifBlank { extraction.modele.orEmpty() },
                        numeroChassis = current.numeroChassis.ifBlank { extraction.numeroChassis.orEmpty() },
                        statusMessage = "Champs véhicule pré-remplis depuis la carte grise. Vérifiez avant d'enregistrer."
                    )
                }
                .onFailure { throwable ->
                    _uiState.value = _uiState.value.copy(
                        isExtractingVehicule = false,
                        error = throwable.message?.takeIf { it.isNotBlank() } ?: "Impossible d'extraire les informations de la carte grise."
                    )
                }
        }
    }

    fun dismissMessages() {
        _uiState.value = _uiState.value.copy(error = null, statusMessage = null, forfaitResult = null)
    }

    fun showError(message: String) {
        _uiState.value = _uiState.value.copy(error = message)
    }

    // Telecharge une piece jointe et demande son ouverture (visionneuse image/PDF du systeme).
    // Miroir de DossierContributeViewModel.viewDocument, adapte : pas de dossierId injecte au
    // constructeur ici, on lit celui du dossier deja cree (no-op si le dossier n'existe pas encore).
    fun viewDocument(doc: DocumentSinistre) {
        val dossierId = _uiState.value.dossier?.id ?: return
        val documentId = doc.id ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isDownloading = true, error = null)
            val fileName = doc.originalFileName ?: doc.fileName ?: "document-$documentId"
            repository.downloadDocument(dossierId, documentId, fileName)
                .onSuccess { uri ->
                    _uiState.value = _uiState.value.copy(
                        isDownloading = false,
                        fileToOpen = FileToOpen(uri, doc.contentType ?: "*/*")
                    )
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        isDownloading = false,
                        error = "Impossible d'ouvrir le document."
                    )
                }
        }
    }

    fun deleteDocument(documentId: Long) {
        val dossierId = _uiState.value.dossier?.id ?: return
        viewModelScope.launch {
            repository.deleteDocument(dossierId, documentId)
                .onSuccess { refreshDocuments(dossierId) }
                .onFailure { _uiState.value = _uiState.value.copy(error = "Impossible de supprimer le document.") }
        }
    }

    // Ouvre une photo pas encore envoyee (fichier local) pour verification avant upload.
    fun viewPendingPhoto(file: File) {
        _uiState.value = _uiState.value.copy(
            fileToOpen = FileToOpen(repository.uriForLocalFile(file), "image/jpeg")
        )
    }

    fun fileOpenHandled() {
        _uiState.value = _uiState.value.copy(fileToOpen = null)
    }

    /**
     * "Enregistrement intermediaire" : cree le dossier si necessaire, envoie les photos en attente,
     * puis tente d'avancer l'etat autant que possible. Chaque etape peut echouer normalement
     * (pieces manquantes, etc) sans que ce soit une erreur fatale : le dossier reste sauvegarde
     * a l'etat atteint.
     */
    fun saveProgress() {
        val state = _uiState.value
        if (state.dossier == null) {
            if (state.telephone.isBlank() || state.intermediaire.isBlank() || state.selectedAssuranceId == null) {
                _uiState.value = state.copy(
                    error = "Téléphone, intermédiaire et assurance sont obligatoires pour créer le dossier."
                )
                return
            }
        }

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, error = null, statusMessage = null)

            var current = _uiState.value.dossier
            if (current == null) {
                val request = buildCreateRequest(_uiState.value)
                val created = repository.createDossierExpress(request)
                created.onFailure {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        error = it.message?.takeIf { m -> m.isNotBlank() } ?: "Impossible de créer le dossier."
                    )
                }
                if (created.isFailure) return@launch
                current = created.getOrNull()
                // Une fois cree, on laisse le routage normal (le "when" de DossierExpressScreen)
                // amener l'agent vers l'ecran photos des que TRAITEMENT_DOSSIER_EXPRESS est
                // atteint : les photos/pieces prises a l'etape 1 sont deja en attente d'upload
                // ci-dessous, donc "Continuer vers le forfait" doit pouvoir y apparaitre tout de
                // suite si tout est complet. Rester sur cette meme page (bouton "Creer le dossier"
                // devenu "Enregistrer" sans action visible) etait confus pour l'agent.
                _uiState.value = _uiState.value.copy(dossier = current)

                // Le dossierId est maintenant connu : on transfere les photos prises AVANT la
                // creation (encore uniquement en memoire jusqu'ici) vers la file d'attente durable
                // (Room), pour qu'elles beneficient desormais du meme filet de securite
                // (SyncWorker) que le reste de l'app, puis on bascule l'observation sur Room.
                val newDossierId = current?.id
                if (newDossierId != null) {
                    val toTransfer = _uiState.value.pendingPhotos
                    toTransfer.forEach { repository.queuePendingUpload(newDossierId, it.file, it.docType) }
                    startObservingPendingUploads(newDossierId)
                }
            } else {
                // Dossier deja cree : l'agent peut revenir editer assure/vehicule/intermediaire a
                // tout moment avant "Fin de mission" (voir showAssureVehiculeForm) ; il faut donc
                // persister ces edits via PUT avant l'upload des photos / avancement d'etat.
                val updatedDossier = current.copy(
                    assure = buildAssureFromState(_uiState.value),
                    vehiculeAssure = buildVehiculeFromState(_uiState.value)
                )
                val putResult = repository.updateDossier(updatedDossier.id, updatedDossier)
                val afterPut = putResult.getOrNull()
                if (afterPut == null) {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        error = putResult.exceptionOrNull()?.message?.takeIf { m -> m.isNotBlank() }
                            ?: "Impossible d'enregistrer les modifications."
                    )
                    return@launch
                }
                current = afterPut
                _uiState.value = _uiState.value.copy(dossier = current)
            }

            val dossierId = current?.id
            if (dossierId == null) {
                _uiState.value = _uiState.value.copy(isSaving = false, error = "Dossier invalide.")
                return@launch
            }

            // Confirme la file d'attente AVANT la tentative immediate : si celle-ci echoue faute
            // de reseau, SyncWorker saura qu'il est autorise a reprendre ces photos tout seul.
            repository.confirmPendingUploads(dossierId)

            // Instantane a jour depuis Room (pas depuis le collecteur pendingUploads, dont la mise
            // a jour est asynchrone) : garantit que les photos qu'on vient de transferer/mettre en
            // file ci-dessus sont bien incluses dans cette tentative d'upload immediate.
            val pendingForUpload = repository.observePendingUploads(dossierId).first()
            val uploadOutcome = uploadPendingPhotos(dossierId, pendingForUpload)
            refreshDocuments(dossierId)

            // Une fois TRAITEMENT_DOSSIER_EXPRESS atteint, "Enregistrer" ne sert qu'a sauvegarder
            // les photos/modifications en cours : on ne retente plus d'avancer l'etat a chaque
            // clic (ca echouait systematiquement avec "Pieces manquantes..." tant que le dossier
            // n'est pas complet, ce qui ressemblait a tort a une erreur alors que l'enregistrement
            // avait bien reussi). Le passage au forfait se fait desormais uniquement via le bouton
            // dedie "Continuer vers le forfait" (deja gate sur les pieces completes cote client).
            val etatAfterSave = _uiState.value.dossier?.etat
            val advanceMessage = if (etatAfterSave == "TRAITEMENT_DOSSIER_EXPRESS") {
                null
            } else {
                advanceStateAsFarAsPossible(dossierId)
            }

            val summary = buildString {
                append("Dossier enregistré (réf. ${_uiState.value.dossier?.reference ?: dossierId})")
                if (uploadOutcome.otherFailed > 0) append(" — ${uploadOutcome.otherFailed} photo(s) non envoyée(s)")
                if (uploadOutcome.networkFailed > 0) {
                    append(" — ${uploadOutcome.networkFailed} photo(s) en attente (hors ligne, envoi automatique dès le retour du réseau)")
                }
                if (advanceMessage != null) {
                    append(". ")
                    append(advanceMessage)
                } else {
                    append(".")
                }
            }
            _uiState.value = _uiState.value.copy(isSaving = false, statusMessage = summary)
        }
    }

    // Nombre d'echecs d'upload immediat, distingue entre "pas de reseau" (la photo reste en attente,
    // SyncWorker la reprendra automatiquement des que la connexion revient — ce n'est pas un vrai
    // echec) et "autre erreur" (ex: rejet serveur, a signaler comme un vrai probleme).
    private data class UploadOutcome(val networkFailed: Int, val otherFailed: Int)

    // Upload immediat (retour visuel dans le resume de saveProgress) de la file d'attente durable :
    // succes -> fichier + ligne Room supprimes ; echec -> ligne laissee telle quelle (PENDING),
    // SyncWorker la reprendra en arriere-plan (pas de logique de retry dupliquee ici).
    private suspend fun uploadPendingPhotos(dossierId: Long, pending: List<PendingUpload>): UploadOutcome {
        if (pending.isEmpty()) return UploadOutcome(0, 0)
        // cf. DossierDetailViewModel.validateAndUpload : evite que SyncWorker (reveille par
        // confirmPendingUploads, appele juste avant par le caller) ne retente en parallele les
        // memes photos et cree des doublons en base.
        repository.markUploading(pending.map { it.id })
        val semaphore = Semaphore(MAX_CONCURRENT_PHOTO_UPLOADS)
        val results = kotlinx.coroutines.coroutineScope {
            pending.map { upload ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        repository.uploadPhoto(dossierId, File(upload.localFilePath), upload.documentType)
                            .onSuccess {
                                File(upload.localFilePath).delete()
                                repository.deletePendingUpload(upload.id)
                            }
                            .onFailure {
                                repository.resetToPendingAfterFailedUpload(upload.id, upload.retryCount, it.message)
                            }
                    }
                }
            }.awaitAll()
        }
        val failed = results.filter { it.isFailure }
        val networkFailed = failed.count { it.exceptionOrNull() is java.io.IOException }
        return UploadOutcome(networkFailed = networkFailed, otherFailed = failed.size - networkFailed)
    }

    // "suspend" (pas un launch interne) : saveProgress() doit attendre que state.documents soit
    // reellement a jour avant de se terminer, sinon le bouton "Continuer vers le forfait" (gate
    // sur requiredExpressDocumentsUploaded, qui lit state.documents) peut rester invisible juste
    // apres l'upload des photos, meme quand tout a bien ete televerse — corrige tant qu'on ne
    // quitte pas l'ecran, sans avoir besoin de sortir/rouvrir le dossier pour forcer un rechargement.
    private suspend fun refreshDocuments(dossierId: Long) {
        repository.getDocuments(dossierId).onSuccess { docs ->
            _uiState.value = _uiState.value.copy(documents = docs)
        }
    }

    /** Boucle d'avancement d'etat : s'arrete sur echec (piece/agent manquant), sur EN_ATTENTE_ACCORD_FORFAIT, ou apres 10 tentatives. */
    private suspend fun advanceStateAsFarAsPossible(dossierId: Long): String {
        var iterations = 0
        while (iterations < MAX_ADVANCE_STATE_ITERATIONS) {
            iterations++
            val result = repository.advanceState(dossierId)
            val advanced = result.getOrNull()
            if (advanced != null) {
                _uiState.value = _uiState.value.copy(dossier = advanced)
                if (advanced.etat == "TRAITEMENT_DOSSIER_EXPRESS") {
                    return "Prêt pour la proposition de forfait."
                }
                continue
            }
            val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                ?: "Impossible de faire avancer l'état du dossier."
            return "Étape actuelle : ${_uiState.value.dossier?.etat ?: "?"}. $msg"
        }
        return "Étape actuelle : ${_uiState.value.dossier?.etat ?: "?"}."
    }

    private fun buildAssureFromState(state: DossierExpressUiState): Assure = Assure(
        nom = state.nom.ifBlank { null },
        prenom = state.prenom.ifBlank { null },
        telephone = state.telephone.ifBlank { null },
        email = state.email.ifBlank { null },
        adresse = null,
        type = null,
        intermediaire = state.intermediaire.ifBlank { null }
    )

    private fun buildVehiculeFromState(state: DossierExpressUiState): Vehicule? =
        if (listOf(state.immatriculation, state.marque, state.modele, state.numeroChassis).any { it.isNotBlank() }) {
            Vehicule(
                immatriculation = state.immatriculation.ifBlank { null },
                marque = state.marque.ifBlank { null },
                modele = state.modele.ifBlank { null },
                usage = null,
                adresse = null,
                numeroChassis = state.numeroChassis.ifBlank { null }
            )
        } else null

    private fun buildCreateRequest(state: DossierExpressUiState): DossierExpressCreateRequest {
        return DossierExpressCreateRequest(
            reference = generateReference(),
            assure = buildAssureFromState(state),
            assurance = Assurance(id = state.selectedAssuranceId ?: 0L, nom = null),
            vehiculeAssure = buildVehiculeFromState(state),
            agentTerrainUserId = agentTerrainUserId,
            agentTerrainUserErId = null,
            express = true
        )
    }

    /** Meme format que le web (dossier-form.component.ts, generateReference()) : DOS-YYYYMMDD-RRRR. */
    private fun generateReference(): String {
        val now = java.util.Calendar.getInstance()
        val year = now.get(java.util.Calendar.YEAR)
        val month = (now.get(java.util.Calendar.MONTH) + 1).toString().padStart(2, '0')
        val day = now.get(java.util.Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
        val random = (0 until 10000).random().toString().padStart(4, '0')
        return "DOS-$year$month$day-$random"
    }

    /**
     * "Terminer mission" : le dossier est dans l'etat unique TRAITEMENT_DOSSIER_EXPRESS, qui
     * couvre a la fois la mission terrain et le forfait. Montant et reponse assure sont saisis
     * ensemble par l'agent (sur place, il a deja les deux en main), donc un seul PUT (une seule
     * entree AccordForfait avec les deux champs) suivi d'un seul advance-state suffit : le
     * backend valide tout d'un coup puis route vers FORFAIT_ACCEPTE (accepte) ou boucle sur
     * TRAITEMENT_DOSSIER_EXPRESS (refuse, l'agent peut alors ressaisir un nouveau montant).
     */
    fun submitForfait() {
        val state = _uiState.value
        val dossier = state.dossier ?: return
        val dossierId = dossier.id
        val montant = state.montantForfait.replace(",", ".").toDoubleOrNull()
        if (montant == null || montant <= 0.0) {
            _uiState.value = state.copy(error = "Montant du forfait invalide.")
            return
        }
        val reponse = state.reponseAssureForfait
        if (reponse == null) {
            _uiState.value = state.copy(error = "Merci d'indiquer si l'assuré a accepté ou refusé le forfait.")
            return
        }

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSubmittingForfait = true, error = null, forfaitResult = null)

            // Proposition + reponse ensemble, dans la meme entree AccordForfait. Motif de rejet
            // uniquement pertinent en cas de refus (ignore/vide sinon). On renvoie l'historique
            // existant (dossier.accordForfaits, tel que lu depuis le serveur) complete de cette
            // nouvelle entree : le backend rejette un PUT dont la liste accordForfaits est plus
            // courte que l'historique deja persiste (DossierService.applyAccordForfaitsFromDto).
            val proposalDossier = dossier.copy(
                accordForfaits = (dossier.accordForfaits ?: emptyList()) + AccordForfait(
                    typeAccord = "FORFAIT",
                    montantForfait = montant,
                    reponseAssureForfait = reponse,
                    motifRejetForfait = if (!reponse) state.motifRejetForfait.ifBlank { null } else null
                )
            )
            val putResult = repository.updateDossier(dossierId, proposalDossier)
            val afterPut = putResult.getOrNull()
            if (afterPut == null) {
                failForfait(putResult.exceptionOrNull(), "Impossible d'enregistrer la proposition de forfait.")
                return@launch
            }
            _uiState.value = _uiState.value.copy(dossier = afterPut)

            // Routage final : accepte -> FORFAIT_ACCEPTE ; refuse -> EN_ATTENTE_ACCORD_FORFAIT,
            // le dossier sort du circuit express et rejoint le circuit normal (responsable accord
            // forfait back-office) - la mission de l'agent terrain s'arrete la dans les deux cas,
            // il n'y a plus rien a saisir sur le telephone.
            val advanceResult = repository.advanceState(dossierId)
            val afterAdvance = advanceResult.getOrNull()
            if (afterAdvance == null) {
                failForfait(advanceResult.exceptionOrNull(), "Impossible de finaliser le dossier.")
                return@launch
            }
            _uiState.value = _uiState.value.copy(dossier = afterAdvance, isSubmittingForfait = false)

            if (afterAdvance.etat == "FORFAIT_ACCEPTE") {
                _uiState.value = _uiState.value.copy(forfaitResult = "Forfait accepté. Dossier finalisé.")
            } else {
                _uiState.value = _uiState.value.copy(
                    forfaitResult = "Forfait refusé par l'assuré. Le dossier est transmis au service accord forfait."
                )
            }
            _finished.emit(Unit)
        }
    }

    private fun failForfait(throwable: Throwable?, fallback: String) {
        val msg = throwable?.message?.takeIf { it.isNotBlank() } ?: fallback
        _uiState.value = _uiState.value.copy(isSubmittingForfait = false, error = msg)
    }
}

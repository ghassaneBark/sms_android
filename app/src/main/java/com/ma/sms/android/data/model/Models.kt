package com.ma.sms.android.data.model

import com.google.gson.annotations.SerializedName

data class PageResponse<T>(
    val content: List<T>,
    val totalElements: Long,
    val totalPages: Int,
    @SerializedName("pageNumber") val number: Int,
    @SerializedName("pageSize") val size: Int
)

data class Dossier(
    val id: Long,
    val reference: String?,
    val referenceAssurance: String?,
    val etat: String?,
    val typeMission: String?,
    val dateCreation: String?,
    val dateSurvenance: String?,
    val villeExpertise: String?,
    val villeSinistre: String?,
    val assure: Assure?,
    val assurance: Assurance?,
    val vehiculeAssure: Vehicule?,
    val agentTerrainUserId: String?,
    val assignedUserId: String?,
    val antenne: AntenneRef?,
    val documents: List<DocumentSinistre>?,
    val accordForfaits: List<AccordForfait>? = null,
    // Phases photo agent terrain (avant/en cours/apres reparation, en noms d'etat) encore
    // pertinentes pour ce dossier, calculees cote backend (DossierState.resolveContributablePhases)
    // a partir du graphe BPMN reel — utilise par DossierContributeScreen. Nullable : absent sur un
    // Dossier issu d'un cache local ecrit avant l'ajout de ce champ (pas de crash, juste vide).
    val contributablePhases: List<String>? = null,
    // Modifiable par l'agent terrain uniquement a l'etat AFFECTATION_AGENT_TERRAIN (cf.
    // DossierDetailScreen) : pilote le routage EN_ATTENTE_ACCORD_FORFAIT vs EN_ATTENTE_ACCORD
    // cote backend des la fin de cette phase.
    val eligiblePourForfait: Boolean? = null,
    // Statut "assure injoignable" (relance telephonique avant prise de photos) : jamais modifie
    // par les transitions d'etat normales (etat ci-dessus), cf. backend DossierService.
    val injoignable: Boolean = false,
    val dateInjoignable: String? = null,
    val tentativesContact: List<TentativeContactAssure>? = null,
    // RDV fixe par l'agent terrain quand l'assure est indisponible pour la prise de photos
    // (cf. backend DossierService.planifierRdv) : masque le dossier de la liste tant que
    // cette date est strictement future (filtrage deja fait cote serveur sur GET /api/dossier).
    val dateRdv: String? = null
)

data class TentativeContactAssure(
    val id: Long? = null,
    val date: String? = null,
    val utilisateur: String? = null,
    val resultat: String, // "REPONDU" | "SANS_REPONSE"
    val commentaire: String? = null,
    val document: DocumentSinistre? = null
)

data class TentativeContactRequest(
    val resultat: String,
    val commentaire: String? = null,
    val documentId: Long? = null
)

data class ContactAssureStatut(
    val nombreJoursSansReponse: Int,
    val nombreRelanceRequis: Int = 3,
    val peutMarquerInjoignable: Boolean,
    val injoignable: Boolean,
    val dateInjoignable: String? = null
)

data class PlanifierRdvRequest(
    val dateRdv: String, // yyyy-MM-dd
    val commentaire: String? = null
)

/** Projection legere d'un dossier ayant un RDV, pour l'ecran "Mon agenda". */
data class AgendaDossierItem(
    val id: Long,
    val reference: String?,
    val assureNom: String?,
    val dateRdv: String?,
    val commentaire: String?
)

data class DossierMessage(
    val id: Long,
    val dossierId: Long,
    val authorUserId: String?,
    val message: String?,
    val createdAt: String?
)

data class DossierMessageCreateRequest(
    val message: String
)

// Reclamation signalee depuis l'application (cf. backend ReclamationController, POST
// api/reclamations, permission "reclamations.gerer").
data class ReclamationCreateRequest(
    val dossierId: Long,
    val origine: String,
    val canal: String,
    val motif: String,
    val priorite: String,
    val objet: String,
    val description: String?,
    val reclamantNom: String?,
    val reclamantTelephone: String?,
    val source: String = "MOBILE",
    // Personne qui traitera la reclamation ; null = le createur.
    val responsableUserId: String? = null,
    // aaaa-mm-jj ; remplace l'echeance calculee par le serveur. null = regle selon la priorite.
    val dateDecheance: String? = null
)

// Personne a qui une reclamation peut etre affectee (GET api/reclamations/responsables-possibles).
data class ResponsableChoix(
    val userId: String,
    val nom: String,
    val roles: List<RoleChoix>? = null
)

data class RoleChoix(
    val code: String,
    val libelle: String
)

data class ReclamationCreated(
    val id: Long,
    val numero: String?
)

data class CurrentPermissions(
    val roles: List<String>?,
    val permissions: List<String>?
)

data class PhotoRetakeRequest(
    val id: Long,
    val phase: String?,
    val returnToEtat: String?,
    val message: String?,
    val requestedBy: String?,
    val requestedByLabel: String?,
    val requestedAt: String?,
    val resolvedAt: String?
)

data class AntenneRef(
    val id: Long?
)

data class AgentTerrainUser(
    val id: String,
    val username: String?,
    val nom: String?,
    val prenom: String?,
    val email: String?
)

data class ReassignAgentTerrainRequest(
    val newAgentTerrainUserId: String
)

data class Assure(
    val nom: String?,
    val prenom: String?,
    val telephone: String?,
    val email: String?,
    val adresse: String?,
    val type: String?,
    val intermediaire: String? = null
)

data class Assurance(
    val id: Long,
    val nom: String?
)

data class Intermediaire(
    val id: Long,
    val nom: String?
)

data class Vehicule(
    val immatriculation: String?,
    val marque: String?,
    val modele: String?,
    val usage: String?,
    val adresse: String?,
    val numeroChassis: String? = null
)

/** Une proposition de forfait pour un dossier (accord/reponse assure, cf. flux "Dossier Express"). */
data class AccordForfait(
    val id: Long? = null,
    val typeAccord: String = "FORFAIT",
    val montantForfait: Double,
    val reponseAssureForfait: Boolean? = null,
    val motifRejetForfait: String? = null
)

/**
 * Corps de la requete de creation d'un dossier depuis le terrain. Dossier normal : express=false et
 * source="MOBILE", le backend l'affecte a l'agent connecte et le place en AFFECTATION_AGENT_TERRAIN.
 */
data class DossierExpressCreateRequest(
    val reference: String,
    val assure: Assure,
    val assurance: Assurance,
    val vehiculeAssure: Vehicule?,
    val agentTerrainUserId: String?,
    val agentTerrainUserErId: String? = null,
    val express: Boolean = true,
    val source: String? = null
)

data class DocumentSinistre(
    val id: Long?,
    val type: String?,
    val fileName: String?,
    val originalFileName: String?,
    val contentType: String?,
    val fileSize: Long?
)

data class AdvanceStateRequest(
    @SerializedName("dummy") val dummy: String? = null
)

/** Resultat de l'extraction IA (vision) depuis la carte grise deja televersee sur le dossier. */
data class VehiculeExtraction(
    val marque: String? = null,
    val modele: String? = null,
    val dateMec: String? = null,
    val immatriculation: String? = null,
    val matriculeWw: String? = null,
    val numeroChassis: String? = null,
    val adresse: String? = null,
    val puissanceFiscale: Int? = null,
    val combustion: String? = null
)

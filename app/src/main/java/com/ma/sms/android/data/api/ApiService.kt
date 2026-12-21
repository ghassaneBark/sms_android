package com.ma.sms.android.data.api

import com.ma.sms.android.data.model.CurrentPermissions
import com.ma.sms.android.data.model.ReclamationCreateRequest
import com.ma.sms.android.data.model.ReclamationCreated
import com.ma.sms.android.data.model.AgendaDossierItem
import com.ma.sms.android.data.model.AgentTerrainUser
import com.ma.sms.android.data.model.Assurance
import com.ma.sms.android.data.model.ContactAssureStatut
import com.ma.sms.android.data.model.Devis
import com.ma.sms.android.data.model.Dossier
import com.ma.sms.android.data.model.DossierExpressCreateRequest
import com.ma.sms.android.data.model.DossierMessage
import com.ma.sms.android.data.model.DossierMessageCreateRequest
import com.ma.sms.android.data.model.DocumentSinistre
import com.ma.sms.android.data.model.Intermediaire
import com.ma.sms.android.data.model.PageResponse
import com.ma.sms.android.data.model.PhotoRetakeRequest
import com.ma.sms.android.data.model.PlanifierRdvRequest
import com.ma.sms.android.data.model.ReassignAgentTerrainRequest
import com.ma.sms.android.data.model.TentativeContactRequest
import com.ma.sms.android.data.model.VehiculeExtraction
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

interface ApiService {

    @GET("api/dossier")
    suspend fun getDossiers(@Query("includeInjoignable") includeInjoignable: Boolean): List<Dossier>

    @GET("api/dossier")
    suspend fun getDossiersWithScope(@Query("scope") scope: String): List<Dossier>

    @GET("api/dossier/{id}")
    suspend fun getDossier(@Path("id") id: Long): Dossier

    @POST("api/dossier")
    suspend fun createDossier(@Body body: DossierExpressCreateRequest): Dossier

    @PUT("api/dossier/{id}")
    suspend fun updateDossier(@Path("id") id: Long, @Body body: Dossier): Dossier

    @GET("api/assurance")
    suspend fun getAssurances(): List<Assurance>

    @GET("api/intermediaire")
    suspend fun getIntermediaires(): List<Intermediaire>

    @GET("api/dossier/{id}/documents")
    suspend fun getDocuments(@Path("id") id: Long): List<DocumentSinistre>

    @Multipart
    @POST("api/dossier/{id}/documents")
    suspend fun uploadDocument(
        @Path("id") id: Long,
        @Part("type") type: RequestBody,
        @Part file: MultipartBody.Part
    ): DocumentSinistre

    @DELETE("api/dossier/{id}/documents/{documentId}")
    suspend fun deleteDocument(
        @Path("id") id: Long,
        @Path("documentId") documentId: Long
    ): Response<Unit>

    @POST("api/dossier/{id}/advance-state")
    suspend fun advanceState(@Path("id") id: Long): Dossier

    @GET("api/dossier/agent-terrain-users")
    suspend fun getAgentTerrainUsers(@Query("antenneId") antenneId: Long?): List<AgentTerrainUser>

    @POST("api/dossier/{id}/reassign-agent-terrain")
    suspend fun reassignAgentTerrain(
        @Path("id") id: Long,
        @Body body: ReassignAgentTerrainRequest
    ): Dossier

    @POST("api/dossier/{id}/tentative-contact")
    suspend fun logTentativeContact(@Path("id") id: Long, @Body body: TentativeContactRequest): Dossier

    @GET("api/dossier/{id}/contact-assure/statut")
    suspend fun getContactAssureStatut(@Path("id") id: Long): ContactAssureStatut

    @POST("api/dossier/{id}/marquer-injoignable")
    suspend fun marquerInjoignable(@Path("id") id: Long): Dossier

    @POST("api/dossier/{id}/reprendre-contact")
    suspend fun reprendreContact(@Path("id") id: Long): Dossier

    @GET("api/dossier/contact-assure-states")
    suspend fun getContactAssureStates(): List<String>

    @POST("api/dossier/{id}/rdv")
    suspend fun planifierRdv(@Path("id") id: Long, @Body body: PlanifierRdvRequest): Dossier

    @GET("api/dossier/agenda")
    suspend fun getAgenda(): List<AgendaDossierItem>

    @POST("api/dossier/{id}/ai/extract-vehicule")
    suspend fun extractVehiculeFromCarteGrise(@Path("id") id: Long): VehiculeExtraction

    @GET("api/dossier/{id}/devis")
    suspend fun getDevisByDossier(@Path("id") id: Long): List<Devis>

    @POST("api/mobile/fcm-token")
    suspend fun registerFcmToken(@Body body: Map<String, String>)

    @GET("api/dossier/{id}/documents/{documentId}/download")
    suspend fun downloadDocument(
        @Path("id") id: Long,
        @Path("documentId") documentId: Long
    ): Response<ResponseBody>

    @GET("api/devis/{id}/pdf")
    suspend fun downloadDevisPdf(@Path("id") id: Long): Response<ResponseBody>

    @GET("api/dossier/{id}/photo-retake-requests")
    suspend fun getPhotoRetakeRequests(@Path("id") id: Long): List<PhotoRetakeRequest>

    @GET("api/dossier/{id}/messages")
    suspend fun getDossierMessages(@Path("id") id: Long): List<DossierMessage>

    @POST("api/dossier/{id}/messages")
    suspend fun postDossierMessage(@Path("id") id: Long, @Body body: DossierMessageCreateRequest): DossierMessage

    @POST("api/reclamations")
    suspend fun createReclamation(@Body body: ReclamationCreateRequest): ReclamationCreated

    @GET("api/reclamations/responsables-possibles")
    suspend fun getResponsablesPossibles(@Query("dossierId") dossierId: Long): List<com.ma.sms.android.data.model.ResponsableChoix>

    @GET("api/admin/role-permissions/me")
    suspend fun getCurrentPermissions(): CurrentPermissions
}

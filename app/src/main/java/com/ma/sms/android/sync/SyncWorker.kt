package com.ma.sms.android.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ma.sms.android.data.repository.DossierRepository

/**
 * Worker WorkManager qui vide la file d'attente durable (PendingUpload) des que la contrainte
 * reseau (CONNECTED) est satisfaite — filet de securite qui garantit qu'une photo capturee finit
 * par etre televersee meme si l'agent ne retape jamais sur "Enregistrer"/"Valider", ou si le
 * processus de l'app est tue par l'OS avant l'upload manuel.
 *
 * Passe par PendingUploadSender, donc par DossierRepository.uploadPhoto (meme forme de requete multipart, meme
 * parsing d'erreur) que le chemin d'upload manuel des ViewModels : pas de logique d'upload
 * parallele/differente ici.
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
    private val repository: DossierRepository
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        repository.sendConfirmedPendingUploads()
        // Le worker s'est execute correctement (qu'il y ait eu des echecs individuels ou non) :
        // ceux-ci resteront en FAILED/PENDING pour le prochain declenchement (connectivite,
        // nouvelle photo mise en file), pas besoin de faire echouer/reessayer tout le worker.
        return Result.success()
    }
}

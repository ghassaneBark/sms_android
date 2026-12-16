package com.ma.sms.android.data.repository

import com.ma.sms.android.data.local.PendingUpload
import com.ma.sms.android.data.local.PendingUploadDao
import com.ma.sms.android.data.local.PendingUploadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Seul point d'envoi de la file d'attente durable, partage par "Valider" (ecrans) et SyncWorker.
 *
 * La reservation d'une photo (pour que les deux chemins ne l'envoient pas en double) vit en memoire
 * et non en base : si l'ecran est quitte ou l'app tuee en plein envoi, elle disparait d'elle-meme et
 * SyncWorker reprend la photo. Un statut "UPLOADING" persiste en base la bloquait definitivement.
 */
class PendingUploadSender(
    private val dao: PendingUploadDao,
    private val upload: suspend (PendingUpload) -> Result<*>,
    private val scheduleSync: () -> Unit
) {
    private val inFlight: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** "Valider" : envoi immediat en parallele. Planifie SyncWorker si tout n'est pas parti. */
    suspend fun sendNow(pending: List<PendingUpload>): List<Result<*>> {
        val claimed = pending.filter { inFlight.add(it.id) }
        var allSent = false
        try {
            val semaphore = Semaphore(MAX_CONCURRENT)
            val results = coroutineScope {
                claimed.map { item ->
                    async(Dispatchers.IO) { semaphore.withPermit { sendClaimed(item) } }
                }.awaitAll()
            }
            allSent = results.none { it.isFailure }
            return results
        } finally {
            inFlight.removeAll(claimed.map { it.id }.toSet())
            if (!allSent) scheduleSync()
        }
    }

    /** SyncWorker : envoi un par un de tout ce qui a ete confirme par l'agent. */
    suspend fun sendAllConfirmed() {
        for (item in dao.getAllConfirmed()) {
            // Au-dela de MAX_RETRY rejets (hors coupures reseau, non comptees), on arrete de
            // reessayer automatiquement ; la photo reste disponible pour un "Valider" manuel.
            if (item.retryCount >= MAX_RETRY) continue
            if (!inFlight.add(item.id)) continue
            try {
                sendClaimed(item, countRejection = true)
            } finally {
                inFlight.remove(item.id)
            }
        }
    }

    private suspend fun sendClaimed(item: PendingUpload, countRejection: Boolean = false): Result<*> {
        // Deja envoyee par l'autre chemin entre la lecture de la file et la reservation.
        if (!dao.exists(item.id)) return Result.success(Unit)
        val result = upload(item)
        // Le resultat doit etre enregistre meme si l'ecran vient d'etre quitte, sinon une photo
        // bien recue par le serveur serait renvoyee en double.
        withContext(NonCancellable) {
            val error = result.exceptionOrNull()
            when {
                error == null -> {
                    dao.delete(item.id)
                    File(item.localFilePath).delete()
                }
                error is CancellationException -> Unit
                else -> {
                    val rejected = error !is IOException || error is FileNotFoundException
                    val retryCount = if (countRejection && rejected) item.retryCount + 1 else item.retryCount
                    val status = if (rejected) PendingUploadStatus.FAILED else PendingUploadStatus.PENDING
                    dao.updateStatus(item.id, status, retryCount, error.message ?: "Erreur inconnue")
                }
            }
        }
        coroutineContext.ensureActive()
        return result
    }

    private companion object {
        const val MAX_CONCURRENT = 4
        const val MAX_RETRY = 10
    }
}

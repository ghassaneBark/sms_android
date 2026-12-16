package com.ma.sms.android.data.repository

import com.ma.sms.android.data.local.PendingUpload
import com.ma.sms.android.data.local.PendingUploadDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class PendingUploadSenderTest {

    private class FakeDao : PendingUploadDao {
        val rows = ConcurrentHashMap<Long, PendingUpload>()
        override suspend fun insert(upload: PendingUpload): Long { rows[upload.id] = upload; return upload.id }
        override fun getByDossier(dossierId: Long): Flow<List<PendingUpload>> = flowOf(rows.values.toList())
        override suspend fun getAllConfirmed() = rows.values.filter { it.confirmed }.sortedBy { it.id }
        override suspend fun exists(id: Long) = rows.containsKey(id)
        override suspend fun confirmForDossier(dossierId: Long) { rows.replaceAll { _, r -> r.copy(confirmed = true) } }
        override suspend fun updateStatus(id: Long, status: String, retryCount: Int, lastError: String?) {
            rows.computeIfPresent(id) { _, r -> r.copy(status = status, retryCount = retryCount, lastError = lastError) }
        }
        override suspend fun delete(id: Long) { rows.remove(id) }
    }

    private val dao = FakeDao()
    private val sent: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    private var syncScheduled = 0

    private fun photo(id: Long, status: String = "PENDING", confirmed: Boolean = true): PendingUpload {
        val file = File.createTempFile("photo", ".jpg").apply { deleteOnExit() }
        return PendingUpload(id, 910, "PHOTO APRES REPARATION", file.absolutePath, 0, status, confirmed = confirmed)
            .also { dao.rows[id] = it }
    }

    private fun sender(upload: suspend (PendingUpload) -> Result<*>) =
        PendingUploadSender(dao, upload) { syncScheduled++ }

    @Test
    fun `hors ligne les photos restent puis partent une seule fois au retour du reseau`() = runBlocking {
        val photos = (1L..6L).map { photo(it) }
        var online = false
        val sender = sender { if (online) { sent += it.id; Result.success(Unit) } else Result.failure<Unit>(IOException("offline")) }

        val results = sender.sendNow(photos)
        assertTrue(results.all { it.isFailure })
        assertEquals(6, dao.rows.size)
        assertTrue(photos.all { File(it.localFilePath).exists() })
        assertEquals(1, syncScheduled)

        repeat(15) { sender.sendAllConfirmed() } // coupures repetees : jamais d'abandon
        assertEquals(6, dao.rows.size)

        online = true
        sender.sendAllConfirmed()
        assertEquals((1L..6L).toList(), sent.sorted())
        assertTrue(dao.rows.isEmpty())
        assertFalse(photos.any { File(it.localFilePath).exists() })
    }

    @Test
    fun `ecran quitte pendant l'envoi les photos sont reprises par la synchro`() = runBlocking {
        val photos = (1L..6L).map { photo(it) }
        val started = CompletableDeferred<Unit>()
        var blocked = true
        val sender = sender {
            if (blocked) { started.complete(Unit); runCatching { awaitCancellation() } }
            else { sent += it.id; Result.success(Unit) }
        }
        val screen = launch(Dispatchers.Default) { sender.sendNow(photos) }
        started.await()
        screen.cancelAndJoin()
        assertEquals(6, dao.rows.size)
        assertEquals(1, syncScheduled)

        blocked = false
        sender.sendAllConfirmed()
        assertEquals((1L..6L).toList(), sent.sorted())
    }

    @Test
    fun `une photo bloquee en UPLOADING par une ancienne version est reprise`() = runBlocking {
        photo(1, status = "UPLOADING")
        sender { sent += it.id; Result.success(Unit) }.sendAllConfirmed()
        assertEquals(listOf(1L), sent.toList())
    }

    @Test
    fun `valider et synchro simultanes n'envoient pas de doublon`() = runBlocking {
        val photos = (1L..40L).map { photo(it) }
        val sender = sender { kotlinx.coroutines.delay(2); sent += it.id; Result.success(Unit) }
        val a = launch(Dispatchers.Default) { sender.sendAllConfirmed() }
        val b = launch(Dispatchers.Default) { sender.sendNow(photos) }
        a.join(); b.join()
        assertEquals((1L..40L).toList(), sent.sorted())
    }

    @Test
    fun `une photo non validee n'est jamais envoyee automatiquement`() = runBlocking {
        photo(1, confirmed = false)
        sender { sent += it.id; Result.success(Unit) }.sendAllConfirmed()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `un rejet serveur est abandonne apres 10 essais mais la photo est conservee`() = runBlocking {
        photo(1)
        var calls = 0
        val sender = sender { calls++; Result.failure<Unit>(IllegalStateException("403")) }
        repeat(15) { sender.sendAllConfirmed() }
        assertEquals(10, calls)
        assertEquals(1, dao.rows.size)
    }
}

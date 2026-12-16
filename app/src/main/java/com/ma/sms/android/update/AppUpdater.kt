package com.ma.sms.android.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.google.gson.Gson
import com.ma.sms.android.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Contenu de /downloads/sms-agent-terrain.json, ecrit par build-android.sh a chaque publication. */
data class PublishedVersion(val versionCode: Long = 0, val versionName: String = "")

sealed interface UpdateState {
    object None : UpdateState
    data class Available(val version: PublishedVersion) : UpdateState
    data class Downloading(val version: PublishedVersion, val percent: Int) : UpdateState
    data class Installing(val version: PublishedVersion) : UpdateState
    data class Failed(val version: PublishedVersion, val message: String) : UpdateState
}

/**
 * Mise a jour de l'app depuis l'app : compare la version installee a celle publiee sur le serveur,
 * telecharge l'APK et ouvre l'installateur d'Android, qui verifie lui-meme que l'APK porte la meme
 * signature. Les photos en attente (Room + filesDir) survivent a une mise a jour.
 *
 * L'installation silencieuse (session PackageInstaller) a ete essayee puis retiree : elle echouait
 * au premier essai sur un vrai telephone, alors que l'installateur d'Android aboutit.
 */
class AppUpdater(private val context: Context) {

    // Client dedie, sans AuthInterceptor : fichiers publics, le jeton n'a pas a y etre envoye.
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    // Scope applicatif : le telechargement ne doit pas s'arreter a une rotation d'ecran.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.None)
    val state: StateFlow<UpdateState> = _state

    private var postponedAt = 0L

    /** Silencieux en cas d'echec (hors ligne, fichier absent) : ne doit jamais gener l'agent. */
    fun check() {
        // Retour dans l'ancienne version apres l'ouverture de l'installateur : l'agent a annule.
        (_state.value as? UpdateState.Installing)?.let { _state.value = UpdateState.Available(it.version) }
        if (_state.value !is UpdateState.None) return
        if (System.currentTimeMillis() - postponedAt < POSTPONE_MS) return
        scope.launch {
            val published = runCatching {
                client.newCall(Request.Builder().url(VERSION_URL).header("Cache-Control", "no-cache").build())
                    .execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        Gson().fromJson(response.body?.string(), PublishedVersion::class.java)
                    }
            }.getOrNull() ?: return@launch
            if (published.versionCode > BuildConfig.VERSION_CODE) {
                _state.compareAndSet(UpdateState.None, UpdateState.Available(published))
            } else {
                // A jour : l'APK laisse pour l'installateur classique ne sert plus.
                File(context.cacheDir, APK_NAME).delete()
            }
        }
    }

    fun postpone() {
        postponedAt = System.currentTimeMillis()
        _state.value = UpdateState.None
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun downloadAndInstall() {
        val version = when (val current = _state.value) {
            is UpdateState.Available -> current.version
            is UpdateState.Failed -> current.version
            else -> return
        }
        _state.value = UpdateState.Downloading(version, 0)
        scope.launch {
            val apk = File(context.cacheDir, APK_NAME)
            try {
                // Deja telecharge (installation annulee puis reprise) : inutile de recommencer.
                if (versionCodeOf(apk) != version.versionCode) {
                    download(apk) { _state.value = UpdateState.Downloading(version, it) }
                    check((versionCodeOf(apk) ?: 0L) > BuildConfig.VERSION_CODE) {
                        "Le fichier de mise à jour reçu n'est pas valide."
                    }
                }
                _state.value = UpdateState.Installing(version)
                // Le fichier est lu par l'installateur apres coup : ne pas le supprimer ici.
                openSystemInstaller(apk)
            } catch (e: IOException) {
                fail("Téléchargement interrompu. Vérifiez votre connexion puis réessayez.")
            } catch (e: Exception) {
                fail(e.message ?: "La mise à jour a échoué.")
            }
        }
    }

    private fun fail(message: String) {
        val version = when (val current = _state.value) {
            is UpdateState.Downloading -> current.version
            is UpdateState.Installing -> current.version
            else -> return
        }
        _state.value = UpdateState.Failed(version, message)
    }

    private fun download(target: File, onProgress: (Int) -> Unit) {
        client.newCall(Request.Builder().url(APK_URL).build()).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body == null) throw IOException("HTTP ${response.code}")
            val total = body.contentLength()
            var received = 0L
            var lastPercent = 0
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        val percent = if (total > 0) (received * 100 / total).toInt() else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            if (total > 0 && received != total) throw IOException("Fichier incomplet")
        }
    }

    /** Version de l'APK telecharge, ou null s'il est absent, incomplet ou d'une autre app. */
    private fun versionCodeOf(apk: File): Long? =
        context.packageManager.getPackageArchiveInfo(apk.path, 0)
            ?.takeIf { it.packageName == context.packageName }
            ?.let { PackageInfoCompat.getLongVersionCode(it) }

    private fun openSystemInstaller(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    private companion object {
        const val APK_NAME = "update.apk"
        const val VERSION_URL = "${BuildConfig.BASE_URL}/downloads/sms-agent-terrain.json"
        const val APK_URL = "${BuildConfig.BASE_URL}/downloads/sms-agent-terrain.apk"
        // "Plus tard" : ne repropose pas a chaque retour sur l'ecran, mais sans laisser trainer.
        const val POSTPONE_MS = 2 * 60 * 60 * 1000L
    }
}

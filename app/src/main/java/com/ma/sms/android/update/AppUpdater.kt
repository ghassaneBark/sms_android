package com.ma.sms.android.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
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
import kotlinx.coroutines.withContext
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
 * telecharge l'APK et l'installe via PackageInstaller. Android verifie lui-meme que l'APK porte la
 * meme signature. Les photos en attente (Room + filesDir) survivent a une mise a jour.
 *
 * Android 12+ : installation sans confirmation quand le systeme l'accepte ; sinon (et sur les
 * versions anterieures) le systeme affiche sa propre confirmation, cf. UpdateInstallReceiver.
 *
 * Certains telephones n'aboutissent pas par cette voie. La tentative et sa cause d'echec sont donc
 * gardees sur disque (l'app peut etre fermee avant la reponse d'Android) : si l'ancienne version
 * tourne encore apres une tentative, la suivante passe par l'installateur classique d'Android.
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

    private val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)

    /** Vrai si cette version a deja ete tentee sans succes (sinon l'app ne la proposerait plus). */
    fun alreadyTried(version: PublishedVersion): Boolean =
        prefs.getLong(KEY_TRIED_VERSION, 0L) == version.versionCode

    /** Cause donnee par Android a la derniere tentative, si elle est connue. */
    val lastError: String? get() = prefs.getString(KEY_LAST_ERROR, null)

    /** Silencieux en cas d'echec (hors ligne, fichier absent) : ne doit jamais gener l'agent. */
    fun check() {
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
            var keepApk = false
            try {
                download(apk) { _state.value = UpdateState.Downloading(version, it) }
                checkApk(apk)
                _state.value = UpdateState.Installing(version)
                if (alreadyTried(version)) {
                    // Lu par l'installateur apres coup : ne pas supprimer le fichier ici.
                    keepApk = true
                    openSystemInstaller(apk)
                } else {
                    // commit() et non apply() : Android peut tuer l'app des l'installation lancee.
                    prefs.edit().putLong(KEY_TRIED_VERSION, version.versionCode).remove(KEY_LAST_ERROR).commit()
                    install(apk)
                }
            } catch (e: IOException) {
                fail("Téléchargement interrompu. Vérifiez votre connexion puis réessayez.")
            } catch (e: Exception) {
                fail(e.message ?: "La mise à jour a échoué.")
            } finally {
                if (!keepApk) apk.delete()
            }
        }
    }

    /** Appele par UpdateInstallReceiver. */
    internal fun fail(message: String) {
        prefs.edit().putString(KEY_LAST_ERROR, message).commit()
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

    private fun checkApk(apk: File) {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
        check(
            info != null && info.packageName == context.packageName &&
                PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE
        ) { "Le fichier de mise à jour reçu n'est pas valide." }
    }

    private fun openSystemInstaller(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    private suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("app", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // MUTABLE requis : le systeme y ajoute le statut et l'ecran de confirmation.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val intent = Intent(context, UpdateInstallReceiver::class.java)
                session.commit(PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    private companion object {
        const val APK_NAME = "update.apk"
        const val KEY_TRIED_VERSION = "tried_version_code"
        const val KEY_LAST_ERROR = "last_error"
        const val VERSION_URL = "${BuildConfig.BASE_URL}/downloads/sms-agent-terrain.json"
        const val APK_URL = "${BuildConfig.BASE_URL}/downloads/sms-agent-terrain.apk"
        // "Plus tard" : ne repropose pas a chaque retour sur l'ecran, mais sans laisser trainer.
        const val POSTPONE_MS = 2 * 60 * 60 * 1000L
    }
}

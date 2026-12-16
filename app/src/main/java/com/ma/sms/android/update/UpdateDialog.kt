package com.ma.sms.android.update

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ma.sms.android.BuildConfig

/** Propose la mise a jour. A n'afficher que sur l'accueil, jamais pendant une prise de photos. */
@Composable
fun UpdateDialog(updater: AppUpdater) {
    val state by updater.state.collectAsState()
    val context = LocalContext.current

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) updater.check()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Autorisation Android "installer des applications inconnues", demandee une seule fois.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (updater.canInstall()) updater.downloadAndInstall()
    }
    fun start() {
        if (updater.canInstall()) {
            updater.downloadAndInstall()
        } else {
            permissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            )
        }
    }

    when (val current = state) {
        UpdateState.None -> Unit
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = { updater.postpone() },
            title = { Text("Mise à jour disponible") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("La version ${current.version.versionName} est disponible (vous avez la ${BuildConfig.VERSION_NAME}).")
                    if (updater.alreadyTried(current.version)) {
                        Text("La tentative précédente n'a pas abouti" + (updater.lastError?.let { " : $it" } ?: "."))
                        Text("Cette fois, l'écran d'installation d'Android va s'ouvrir : touchez « Mettre à jour » ou « Installer » et attendez la fin.")
                    }
                    Text("L'application se fermera à la fin de l'installation : rouvrez-la ensuite. Vos photos en attente sont conservées.")
                    if (!updater.canInstall()) {
                        Text("Android va d'abord vous demander d'autoriser cette application à installer des mises à jour : activez l'option, puis revenez en arrière.")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { start() }) { Text("Mettre à jour") } },
            dismissButton = { TextButton(onClick = { updater.postpone() }) { Text("Plus tard") } }
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Téléchargement… ${current.percent} %") },
            text = { LinearProgressIndicator(progress = { current.percent / 100f }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {}
        )
        is UpdateState.Installing -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Installation…") },
            text = { Text("Si Android affiche une demande, acceptez-la. N'ouvrez pas et ne fermez pas l'application avant la fin.") },
            // Echappatoire si l'ecran de confirmation d'Android a ete ferme sans reponse.
            confirmButton = { TextButton(onClick = { updater.postpone() }) { Text("Fermer") } }
        )
        is UpdateState.Failed -> AlertDialog(
            onDismissRequest = { updater.postpone() },
            title = { Text("Mise à jour non installée") },
            text = { Text(current.message) },
            confirmButton = { TextButton(onClick = { start() }) { Text("Réessayer") } },
            dismissButton = { TextButton(onClick = { updater.postpone() }) { Text("Plus tard") } }
        )
    }
}

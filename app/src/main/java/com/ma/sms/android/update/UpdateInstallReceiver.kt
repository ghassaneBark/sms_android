package com.ma.sms.android.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import com.ma.sms.android.SmsApplication

/** Suite donnee par Android a l'installation lancee par AppUpdater. */
class UpdateInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val updater = (context.applicationContext as SmsApplication).appUpdater
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirmation == null) {
                    updater.fail("La mise à jour a échoué.")
                } else {
                    context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            // L'app est remplacee et son processus arrete : rien a faire.
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> updater.fail("Installation annulée.")
            PackageInstaller.STATUS_FAILURE_STORAGE -> updater.fail("Espace de stockage insuffisant sur le téléphone.")
            else -> updater.fail(
                "Installation refusée par le téléphone (${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cause inconnue"})."
            )
        }
    }
}

package com.ma.sms.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.compose.rememberNavController
import com.ma.sms.android.navigation.NavGraph
import com.ma.sms.android.sync.SyncScheduler
import com.ma.sms.android.ui.theme.SmsTheme

class MainActivity : ComponentActivity() {

    // Dossier vise par une notification push (RDV du jour, affectation...) tapee par
    // l'utilisateur, cf. SmsFirebaseMessagingService.showNotification - consomme une seule fois
    // par NavGraph (onPendingDossierIdHandled) pour ne pas re-naviguer a chaque recomposition.
    private var pendingDossierId by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SmsApplication
        pendingDossierId = extractDossierId(intent)
        setContent {
            SmsTheme {
                val navController = rememberNavController()
                NavGraph(
                    navController = navController,
                    app = app,
                    pendingDossierId = pendingDossierId,
                    onPendingDossierIdHandled = { pendingDossierId = null }
                )
            }
        }
    }

    // launchMode="singleTask" (cf. AndroidManifest) : un tap sur la notification alors que
    // l'app est deja ouverte en arriere-plan reutilise l'instance existante via onNewIntent,
    // plutot que de recreer l'Activity (onCreate ne serait pas rappele dans ce cas).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractDossierId(intent)?.let { pendingDossierId = it }
    }

    private fun extractDossierId(intent: Intent?): Long? {
        if (intent?.hasExtra("dossierId") != true) return null
        val id = intent.getLongExtra("dossierId", -1L)
        return id.takeIf { it > 0 }
    }

    override fun onResume() {
        super.onResume()
        SyncScheduler.enqueue(applicationContext)
    }
}

package com.ma.sms.android.ui.detail

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dossier 2508 (28/12/2026) : photos prises apres "Fin de mission", refusees par le serveur. */
class CaptureHorsPhaseTest {

    @Test
    fun captureSeulementPendantLesPhasesAgentTerrain() {
        listOf("AFFECTATION_AGENT_TERRAIN", "ATTENTE_EXPERTISE_SR", "ATTENTE_PHOTO_FIN_REPARATION", "TRAITEMENT_DOSSIER_EXPRESS")
            .forEach { assertTrue(it, captureAutoriseePourEtat(it)) }
        listOf("EN_ATTENTE_COMPLEMENT_DOCUMENT", "ACCORD_SUR_DEVIS", "FIN_DE_TRAITEMENT")
            .forEach { assertFalse(it, captureAutoriseePourEtat(it)) }
    }

    @Test
    fun horsPhase_seulesLesPhotosDeContributionPartent() {
        val etat = "EN_ATTENTE_COMPLEMENT_DOCUMENT"
        assertFalse(photoEnvoyablePourEtat("Photos vehicules - Face avant", etat))
        assertFalse(photoEnvoyablePourEtat("$EXTRA_VEHICLE_PHOTO_PREFIX 123", etat))
        assertFalse(photoEnvoyablePourEtat("Carte grise", etat))
        assertTrue(photoEnvoyablePourEtat("PHOTOS EN COURS DE REPARATION - Face avant", etat))
        assertTrue(photoEnvoyablePourEtat("PHOTO APRES REPARATION - Face avant", etat))
        assertTrue(photoEnvoyablePourEtat("Photos vehicules - Face avant", "AFFECTATION_AGENT_TERRAIN"))
    }
}

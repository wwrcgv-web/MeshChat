package com.example.meshchat

/** État affichable d'un message privé, déduit du texte de statut stocké (hérité). */
enum class Etat { ATTENTE, ENVOYE, RECU, LU, ECHEC }

/** Traduit le statut stocké en état affichable. Ne modifie rien. */
fun etatDe(statut: String?): Etat? = when {
    statut.isNullOrBlank() -> null
    statut.contains("Lu") || statut.contains("Read") -> Etat.LU
    statut.contains("Reçu") || statut.contains("Received") -> Etat.RECU
    statut.contains("Parti") || statut.contains("Envoyé") || statut.contains("Sent") -> Etat.ENVOYE
    statut.contains("En attente") || statut.contains("Waiting") -> Etat.ATTENTE
    statut.contains("Non envoyé") || statut.contains("Not sent") -> Etat.ECHEC
    else -> null
}

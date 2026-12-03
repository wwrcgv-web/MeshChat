package com.example.meshchat

import android.content.Context
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.SecretKey

/**
 * Envoi d'un fichier (photo, vocal ou vidéo) par le relais Internet, en morceaux.
 * Les morceaux sont chiffrés un par un, puis déposés. Le relais ne voit que du chiffré.
 * Retourne l'identifiant du fichier si tous les morceaux sont acceptés, sinon null.
 * À appeler hors du fil principal : chaque dépôt est une requête réseau.
 */
object RelayFile {

    /** Taille maximale d'une vidéo envoyée par Internet : 20 Mo. */
    const val MAX_VIDEO_BYTES = 20 * 1024 * 1024

    private const val ESSAIS_PAR_MORCEAU = 2

    /** Dépôts simultanés : trois au plus, pour ne pas saturer le relais ni la batterie. */
    private const val ENVOIS_SIMULTANES = 3

    /** Plafond du récepteur : au-delà, il refuse les morceaux. */
    private const val MAX_MORCEAUX = 250

    /** Identifiant retenu (si complet) et premier échec rencontré, propre à cet appel. */
    data class ResultatFichier(val fileId: String?, val echec: RelayClient.ResultatDepot?)

    fun envoyer(
        context: Context,
        cleSecrete: SecretKey,
        destinatairePubHex: String,
        donnees: ByteArray,
        type: String,
        idForce: String? = null
    ): ResultatFichier {
        if (!RelayClient.isEnabled(context)) {
            return ResultatFichier(null, RelayClient.ResultatDepot(false, 0, "mode Sans Internet"))
        }
        if (donnees.isEmpty()) {
            return ResultatFichier(null, RelayClient.ResultatDepot(false, 0, "fichier vide"))
        }
        if (donnees.size > MAX_VIDEO_BYTES || RelayChunks.nombreDeMorceaux(donnees.size) > MAX_MORCEAUX) {
            return ResultatFichier(null, RelayClient.ResultatDepot(false, 413, "fichier trop lourd : 20 Mo maximum"))
        }
        val destinataire = RelayDispatch.boiteDe(destinatairePubHex)
        val fileId = idForce ?: RelayChunks.nouvelId()
        val total = RelayChunks.nombreDeMorceaux(donnees.size)
        val echec = AtomicBoolean(false)
        val premierEchec = java.util.concurrent.atomic.AtomicReference<RelayClient.ResultatDepot?>(null)
        val pool = Executors.newFixedThreadPool(minOf(ENVOIS_SIMULTANES, total))
        return try {
            val taches = (1..total).map { numero ->
                pool.submit(Callable {
                    if (echec.get()) {
                        false
                    } else {
                        val m = RelayChunks.morceau(donnees, type, cleSecrete, fileId, numero, total)
                        var ok = false
                        for (essai in 1..ESSAIS_PAR_MORCEAU) {
                            val resultat = RelayClient.deposer(context, destinataire, m.contenuChiffre)
                            if (resultat.ok) {
                                ok = true
                                break
                            }
                            premierEchec.compareAndSet(null, resultat)
                        }
                        if (!ok) echec.set(true)
                        ok
                    }
                })
            }
            var tousReussis = true
            for (tache in taches) {
                // Une tâche qui plante compte comme un échec d'envoi, jamais comme un plantage
                val reussi = try {
                    tache.get()
                } catch (e: Exception) {
                    false
                }
                if (!reussi) {
                    tousReussis = false
                    echec.set(true)
                }
            }
            if (tousReussis) ResultatFichier(fileId, null)
            else ResultatFichier(null, premierEchec.get() ?: RelayClient.ResultatDepot(false, 0, "échec inconnu"))
        } catch (e: Exception) {
            ResultatFichier(null, RelayClient.ResultatDepot(false, 0, "erreur interne d'envoi"))
        } finally {
            // Fermé dans tous les cas : succès, échec, exception
            pool.shutdown()
        }
    }
}

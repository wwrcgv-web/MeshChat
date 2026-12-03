package com.example.meshchat

import android.content.Context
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

    fun envoyer(
        context: Context,
        cleSecrete: SecretKey,
        destinatairePubHex: String,
        donnees: ByteArray,
        type: String,
        idForce: String? = null
    ): String? {
        if (!RelayClient.isEnabled(context)) return null
        if (donnees.isEmpty()) return null
        val destinataire = RelayDispatch.boiteDe(destinatairePubHex)
        val fileId = idForce ?: RelayChunks.nouvelId()
        val total = RelayChunks.nombreDeMorceaux(donnees.size)
        val echec = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(minOf(ENVOIS_SIMULTANES, total))
        return try {
            val taches = (1..total).map { numero ->
                pool.submit {
                    if (echec.get()) return@submit false
                    val m = RelayChunks.morceau(donnees, type, cleSecrete, fileId, numero, total)
                    var ok = false
                    for (essai in 1..ESSAIS_PAR_MORCEAU) {
                        if (RelayClient.deposer(context, destinataire, m.contenuChiffre)) {
                            ok = true
                            break
                        }
                    }
                    if (!ok) echec.set(true)
                    ok
                }
            }
            if (taches.any { !it.get() }) null else fileId
        } catch (e: Exception) {
            null
        } finally {
            pool.shutdown()
        }
    }
}

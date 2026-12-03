package com.example.meshchat

import android.content.Context
import android.util.Base64
import com.example.meshchat.crypto.CryptoEngine
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKey

/**
 * Envoi d'un message texte par le relais Internet, quand le destinataire n'est pas à portée.
 * Le contenu chiffré porte un identifiant de message : « ID:<msgId>|<texte> ».
 * Le relais ne voit que du chiffré. Ne fait rien si Internet est désactivé.
 */
object RelayDispatch {

    /** Préfixe de dérivation de boîte, identique à celui du Worker (v2). */
    private const val PREFIXE_BOITE = "samchat-relais-v2:"

    /**
     * Boîte d'un destinataire, dérivée de sa clé publique d'identité. Le relais ne voit jamais
     * l'identifiant du contact, et ne peut pas revendiquer une boîte qui n'est pas la sienne.
     */
    fun boiteDe(cleIdentiteHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((PREFIXE_BOITE + cleIdentiteHex.lowercase()).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Nouvel identifiant de message (16 caractères hexadécimaux). */
    fun nouvelId(): String {
        val octets = ByteArray(8).also { SecureRandom().nextBytes(it) }
        return octets.joinToString("") { "%02x".format(it) }
    }

    /**
     * Chiffre « ID:<msgId>|<texte> » avec la clé partagée puis le dépose sur le relais.
     * Retourne l'identifiant du message si le relais l'a accepté, sinon null.
     */
    /** Identifiant retenu (si accepté) et résultat du dépôt, propre à cet appel. */
    data class ResultatEnvoi(val id: String?, val depot: RelayClient.ResultatDepot)

    fun envoyerParRelais(
        context: Context,
        cleSecrete: SecretKey,
        destinatairePubHex: String,
        texte: String,
        idForce: String? = null
    ): ResultatEnvoi {
        if (!RelayClient.isEnabled(context)) {
            return ResultatEnvoi(null, RelayClient.ResultatDepot(false, 0, "mode Sans Internet"))
        }
        val msgId = idForce ?: nouvelId()
        val chiffre = CryptoEngine.encrypt("ID:$msgId|$texte".toByteArray(Charsets.UTF_8), cleSecrete)
        val contenu = Base64.encodeToString(chiffre, Base64.NO_WRAP)
        val depot = RelayClient.deposer(context, boiteDe(destinatairePubHex), contenu)
        return ResultatEnvoi(if (depot.ok) msgId else null, depot)
    }
}

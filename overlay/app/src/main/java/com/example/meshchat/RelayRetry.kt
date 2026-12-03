package com.example.meshchat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Relance Internet des messages texte dont le dépôt a échoué.
 * Trois tentatives au maximum, espacées de 30 s, 60 s puis 120 s, abandon après 24 h.
 * L'identifiant du message est réutilisé : un message livré deux fois n'apparaît qu'une fois.
 */
object RelayRetry {

    private const val FICHIER = "relance.json"
    private const val MAX_ESSAIS = 3
    private const val VIE_MS = 24L * 60 * 60 * 1000
    private val io = Executors.newSingleThreadExecutor()
    private val enCours = AtomicBoolean(false)

    private fun fichier(context: Context) = File(context.filesDir, FICHIER)

    private fun lire(context: Context): MutableList<JSONObject> {
        val f = fichier(context)
        if (!f.exists()) return mutableListOf()
        return try {
            val array = JSONArray(f.readText())
            MutableList(array.length()) { array.getJSONObject(it) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun ecrire(context: Context, entrees: List<JSONObject>) {
        val f = fichier(context)
        val array = JSONArray()
        entrees.forEach { array.put(it) }
        try {
            val tmp = File(f.absolutePath + ".tmp")
            tmp.writeText(array.toString())
            tmp.renameTo(f)
        } catch (e: Exception) {
            // Écriture impossible : la liste reste en mémoire jusqu'au prochain passage
        }
    }

    /** Met une photo ou un vocal en attente de relance : les octets sont conservés sur disque. */
    @Synchronized
    fun enfilerFichier(context: Context, chat: String, id: String, type: String, chemin: String) {
        val entrees = lire(context)
        if (entrees.any { it.optString("id") == id }) return
        entrees.add(
            JSONObject()
                .put("chat", chat)
                .put("id", id)
                .put("type", type)
                .put("chemin", chemin)
                .put("texte", "")
                .put("tentatives", 0)
                .put("prochain", 0L)
                .put("cree", System.currentTimeMillis())
        )
        ecrire(context, entrees)
    }

    /** Met un message en attente de relance. Un même identifiant n'est enregistré qu'une fois. */
    @Synchronized
    fun enfiler(context: Context, chat: String, id: String, texte: String) {
        val entrees = lire(context)
        if (entrees.any { it.optString("id") == id }) return
        val entree = JSONObject()
            .put("chat", chat)
            .put("id", id)
            .put("texte", texte)
            .put("tentatives", 0)
            .put("prochain", 0L)
            .put("cree", System.currentTimeMillis())
        entrees.add(entree)
        ecrire(context, entrees)
    }

    /** Relance ce qui est dû. Hors du fil principal : chaque essai est une requête réseau. */
    fun relancer(context: Context) {
        if (!RelayClient.isEnabled(context)) return
        if (!enCours.compareAndSet(false, true)) return
        val app = context.applicationContext
        io.execute {
            try {
                val maintenant = System.currentTimeMillis()
                val restantes = mutableListOf<JSONObject>()
                val entrees = lire(app)
                for ((index, entree) in entrees.withIndex()) {
                    val age = maintenant - entree.optLong("cree", maintenant)
                    if (age > VIE_MS) {
                        MeshState.marquerEchec(entree.optString("id"))
                        MeshState.addJournal("Relance abandonnée : ${entree.optString("id")} (trop ancien)")
                        continue
                    }
                    if (entree.optLong("prochain", 0L) > maintenant) {
                        restantes.add(entree)
                        continue
                    }
                    val chat = entree.optString("chat")
                    val id = entree.optString("id")
                    val texte = entree.optString("texte")
                    val cle = LocalIdentity.sharedKeyWith(app, chat)
                    val pub = LocalIdentity.peerPublicHex(app, chat)
                    if (cle == null || pub == null) {
                        // Clé pas encore disponible : on garde l'entrée pour un prochain passage
                        MeshState.addJournal("Relance différée : ${chat.take(6)} (clé absente)")
                        restantes.add(entree)
                        continue
                    }
                    val type = entree.optString("type", "texte")
                    val chemin = entree.optString("chemin", "")
                    val source = if (type == "texte") null else File(chemin)
                    if (source != null && !source.exists()) {
                        MeshState.marquerEchec(id)
                        MeshState.addJournal("Relance abandonnée : $id (fichier absent)")
                        continue
                    }
                    val succes: Boolean
                    val echec: RelayClient.ResultatDepot?
                    if (type == "texte") {
                        val envoi = RelayDispatch.envoyerParRelais(app, cle, pub, texte, id)
                        succes = envoi.id != null
                        echec = envoi.depot
                    } else {
                        val envoi = RelayFile.envoyer(app, cle, pub, source!!.readBytes(), type, id)
                        succes = envoi.fileId != null
                        echec = envoi.echec
                    }
                    if (succes) {
                        MeshState.marquerEnvoye(id)
                        if (source != null) source.delete()
                        MeshState.addJournal("Relance réussie : $id")
                        continue
                    }
                    val code = echec?.code ?: 0
                    val motif = echec?.motif ?: "échec inconnu"
                    if (code == 429) {
                        // Limite du relais : on reporte et on arrête ce passage, sans marteler
                        entree.put("prochain", maintenant + 5 * 60_000L)
                        restantes.add(entree)
                        restantes.addAll(entrees.drop(index + 1))
                        MeshState.addJournal("Relance reportée : $id (limite du relais, 5 min)")
                        break
                    }
                    if (code == 413) {
                        if (source != null) source.delete()
                        MeshState.marquerEchec(id)
                        MeshState.addJournal("Relance abandonnée : $id ($motif)")
                        continue
                    }
                    val essais = entree.optInt("tentatives", 0) + 1
                    if (essais >= MAX_ESSAIS) {
                        if (source != null) source.delete()
                        MeshState.marquerEchec(id)
                        MeshState.addJournal("Relance abandonnée : $id (3 essais, $motif)")
                        continue
                    }
                    entree.put("tentatives", essais)
                    entree.put("prochain", maintenant + 30_000L * essais)
                    restantes.add(entree)
                    MeshState.addJournal("Relance échouée : $id (essai $essais, HTTP $code — $motif)")
                }
                ecrire(app, restantes)
            } finally {
                enCours.set(false)
            }
        }
    }
}

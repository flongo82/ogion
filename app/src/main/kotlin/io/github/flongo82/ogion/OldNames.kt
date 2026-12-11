package io.github.flongo82.ogion

import android.app.NotificationManager
import android.content.Context
import androidx.core.content.edit
import java.io.File

/**
 * Until 2026-12-11 Ogion named its files, settings and notification channels in Italian. When
 * the English version starts for the first time, this moves what is already on the phone to
 * the new names, so nothing is lost: above all the key of the TDLib database, without which
 * Telegram would need a new sign-in, and the voice notes still waiting to be sent.
 *
 * Every step does nothing when the old name is not there, so running it again is harmless;
 * [OgionApp] runs it at every start, before anything else reads those files.
 */
object OldNames {
    /** In the app's private files: old name → new name. */
    val FILES = listOf(
        "chiamate" to "calls",
        "diario.txt" to "diary.txt",
        "diario.1.txt" to "diary.1.txt",
        "prove" to "test-audio",
        "vocali" to "voice-notes",
    )

    /** Inside a moved folder, the end of a file name: old → new. */
    val ENDINGS = mapOf(
        "calls" to listOf("-MANDATO.wav" to "-SENT.wav", "-SCARTATA.wav" to "-REJECTED.wav"),
        "voice-notes" to listOf(".inviato" to ".sent"),
    )

    /** Settings, file by file: old key → new key. */
    val KEYS = mapOf(
        "ogion" to listOf("ascolto_voluto" to "listening_wanted"),
        "telegram" to listOf("chiave_database" to "database_key", "invio_da" to "send_from", "chat_sazed" to "sazed_chat"),
    )

    /** The old notification channels: the new ones are created with the English ids. */
    val CHANNELS = listOf("ascolto", "avvisi")

    fun migrate(context: Context) {
        moveFiles(context.filesDir)
        for ((file, pairs) in KEYS) {
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val moves = keyMoves(prefs.all, pairs)
            if (moves.isEmpty()) continue
            prefs.edit {
                for ((old, new, value) in moves) {
                    when (value) {
                        is Boolean -> putBoolean(new, value)
                        is Int -> putInt(new, value)
                        is Long -> putLong(new, value)
                        is Float -> putFloat(new, value)
                        is String -> putString(new, value)
                    }
                    remove(old)
                }
            }
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        for (id in CHANNELS) if (manager.getNotificationChannel(id) != null) manager.deleteNotificationChannel(id)
        File(context.cacheDir, "voce-calda.wav").delete()
    }

    /**
     * Moves the old files and folders in [dir] to their new names, and renames the endings in
     * the moved folders. If the new folder already exists, the old files go into it one by one,
     * without overwriting. Returns what it moved, as "old → new".
     */
    fun moveFiles(dir: File): List<String> {
        val done = mutableListOf<String>()
        for ((oldName, newName) in FILES) {
            val old = File(dir, oldName)
            val new = File(dir, newName)
            if (!old.exists()) continue
            if (!new.exists()) {
                if (old.renameTo(new)) done += "$oldName → $newName"
            } else if (old.isDirectory && new.isDirectory) {
                old.listFiles()?.forEach { child ->
                    val target = File(new, child.name)
                    if (!target.exists() && child.renameTo(target)) done += "$oldName/${child.name} → $newName/"
                }
                old.delete()
            }
        }
        for ((folder, endings) in ENDINGS) {
            File(dir, folder).listFiles()?.forEach { file ->
                val (oldEnd, newEnd) = endings.firstOrNull { file.name.endsWith(it.first) } ?: return@forEach
                val target = File(file.parentFile, file.name.removeSuffix(oldEnd) + newEnd)
                if (!target.exists() && file.renameTo(target)) done += "$folder/${file.name} → ${target.name}"
            }
        }
        return done
    }

    /** The settings to move: (old key, new key, value), only where the new key is not set yet. */
    fun keyMoves(existing: Map<String, *>, pairs: List<Pair<String, String>>): List<Triple<String, String, Any>> =
        pairs.mapNotNull { (old, new) ->
            val value = existing[old] ?: return@mapNotNull null
            if (new in existing) null else Triple(old, new, value)
        }
}

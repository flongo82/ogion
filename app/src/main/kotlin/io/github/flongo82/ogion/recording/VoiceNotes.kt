package io.github.flongo82.ogion.recording

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.telegram.Delivery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The recorded voice notes, in the app's private storage. Right after recording, a voice note
 * stays "waiting" for [GRACE_MS]: it can still be cancelled from the notification. Then it goes
 * to [Delivery], which sends it to the agent. A sent voice note has an empty file "….ogg.sent"
 * next to it, so this is known even after a reboot. The last [KEEP] voice notes are kept.
 */
object VoiceNotes {
    /**
     * Waiting (can be cancelled), to send (ready, or recorded before signing in to
     * Telegram), sending, sent, not sent (error).
     */
    enum class Status { WAITING, READY, SENDING, SENT, FAILED }

    data class Note(val file: File, val agent: Agent, val timeMillis: Long, val durationMs: Long, val status: Status)

    const val GRACE_MS = 8_000L
    private const val KEEP = 20
    private const val DIR = "voice-notes"
    private const val SENT_SUFFIX = ".sent"
    private val nameFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    private val main = Handler(Looper.getMainLooper())
    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    val notes: StateFlow<List<Note>> = _notes.asStateFlow()
    private var loaded = false

    /** Loads the voice notes already saved (once per process). */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val notes = dir(context).listFiles { f -> f.extension == "ogg" }.orEmpty().mapNotNull(::parse)
        _notes.value = notes.sortedByDescending { it.timeMillis }
    }

    /** Saves a freshly recorded message; it can take a few hundred milliseconds. */
    fun save(context: Context, agent: Agent, pcm: ShortArray) {
        load(context)
        val now = System.currentTimeMillis()
        val durationMs = pcm.size * 1000L / SAMPLE_RATE
        val stamp = nameFormat.format(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), ZoneId.systemDefault()))
        val file = File(dir(context), "${agent.name.lowercase()}-$stamp-${durationMs}ms.ogg")
        OpusFile.write(pcm, file)
        val note = Note(file, agent, now, durationMs, Status.WAITING)
        _notes.update { (listOf(note) + it).also { all -> all.drop(KEEP).forEach { old -> remove(old.file) } }.take(KEEP) }
        Notifications.showNote(context.applicationContext, note)
        main.postDelayed({ ready(context.applicationContext, file) }, GRACE_MS)
    }

    /** Cancels (or deletes) a voice note. */
    fun delete(context: Context, file: File) {
        remove(file)
        _notes.update { notes -> notes.filterNot { it.file == file } }
        Notifications.cancelNote(context, file)
    }

    private fun ready(context: Context, file: File) {
        if (!file.exists()) return
        setStatus(file, Status.READY)
        Notifications.cancelNote(context, file)
        _notes.value.firstOrNull { it.file == file }?.let { Delivery.onReady(context, it) }
    }

    fun setStatus(file: File, status: Status) {
        _notes.update { notes -> notes.map { if (it.file == file) it.copy(status = status) else it } }
    }

    /** The voice note reached the agent: this is also marked on file. */
    fun markSent(file: File) {
        if (file.exists()) runCatching { sentMarker(file).createNewFile() }
        setStatus(file, Status.SENT)
    }

    private fun remove(file: File) {
        file.delete()
        sentMarker(file).delete()
    }

    private fun sentMarker(file: File) = File(file.path + SENT_SUFFIX)

    fun find(name: String): File? = _notes.value.firstOrNull { it.file.name == name }?.file

    private fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    /** The file name gives agent, time and duration: "sazed-20261207-153012-4200ms.ogg". */
    private fun parse(file: File): Note? {
        val parts = file.nameWithoutExtension.split("-")
        if (parts.size != 4) return null
        val agent = Agent.entries.firstOrNull { it.name.lowercase() == parts[0] } ?: return null
        val time = runCatching { LocalDateTime.parse("${parts[1]}-${parts[2]}", nameFormat) }.getOrNull() ?: return null
        val duration = parts[3].removeSuffix("ms").toLongOrNull() ?: return null
        val millis = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val status = if (sentMarker(file).exists()) Status.SENT else Status.READY
        return Note(file, agent, millis, duration, status)
    }
}

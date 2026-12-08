package io.github.flongo82.ogion.telegram

import android.content.Context
import android.util.Log
import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.recording.VoiceNotes
import io.github.flongo82.ogion.recording.VoiceNotes.Status

/**
 * Delivers the ready voice notes to the agent. Only Sazed for now: the voice note goes from my
 * Telegram account to its bot.
 *
 * Voice notes recorded since Ogion was first able to send one go out on their own (see
 * [Telegram.sendFrom]); earlier ones (the tests) stay on the phone and are only sent by hand,
 * from the screen. If Telegram is not ready the voice note stays "to send" and goes out as soon
 * as it is.
 */
object Delivery {
    /** The seconds to cancel a voice note are up. */
    fun onReady(context: Context, note: VoiceNotes.Note) {
        if (automatic(note)) send(context, note)
    }

    /** Telegram is ready: the voice notes left behind go out. */
    fun sendPending(context: Context) {
        VoiceNotes.notes.value.filter { it.status == Status.READY && automatic(it) }.forEach { send(context, it) }
    }

    /**
     * Sends a voice note, also by hand from the screen. Without Telegram ready it does
     * nothing. The status is checked and changed in one go: a double tap on "Send", or the bot
     * verified right as the voice note becomes ready, does not send it twice.
     */
    @Synchronized
    fun send(context: Context, note: VoiceNotes.Note) {
        val current = VoiceNotes.notes.value.firstOrNull { it.file == note.file } ?: return
        if (current.agent != Agent.SAZED || current.status !in SENDABLE) return
        if (!Telegram.canSend || !current.file.exists()) return
        VoiceNotes.setStatus(note.file, Status.SENDING)
        Telegram.sendVoiceNote(note.file, note.durationMs) { result ->
            result
                .onSuccess {
                    Log.i(TAG, "Voice note sent to Sazed: ${note.file.name}")
                    VoiceNotes.markSent(note.file)
                }
                .onFailure { error ->
                    Log.w(TAG, "Voice note not sent: ${note.file.name}: ${error.message}")
                    // Deleted while it was going out: nothing to resend, no alert.
                    if (!note.file.exists()) return@onFailure
                    VoiceNotes.setStatus(note.file, Status.FAILED)
                    Notifications.showSendFailed(context.applicationContext, note, error.message.orEmpty())
                }
        }
    }

    private fun automatic(note: VoiceNotes.Note) =
        note.agent == Agent.SAZED && Telegram.sendFrom > 0 && note.timeMillis >= Telegram.sendFrom

    /** Ready, or not sent and to be resent; never while it can still be cancelled. */
    private val SENDABLE = setOf(Status.READY, Status.FAILED)
    private const val TAG = "Ogion"
}

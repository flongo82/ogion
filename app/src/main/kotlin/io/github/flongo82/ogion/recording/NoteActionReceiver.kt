package io.github.flongo82.ogion.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/** The "Cancel" button on the notification of a freshly recorded voice note. */
class NoteActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val name = intent.getStringExtra(EXTRA_NAME) ?: return
        // Only a file name, never a path: deletion happens inside the voice notes folder.
        if (name.contains('/')) return
        VoiceNotes.load(context)
        VoiceNotes.delete(context, VoiceNotes.find(name) ?: File(File(context.filesDir, "voice-notes"), name))
    }

    companion object {
        const val ACTION_CANCEL = "io.github.flongo82.ogion.CANCEL_VOICE_NOTE"
        const val EXTRA_NAME = "name"
    }
}

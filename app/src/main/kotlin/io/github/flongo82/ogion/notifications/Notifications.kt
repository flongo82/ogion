package io.github.flongo82.ogion.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.flongo82.ogion.MainActivity
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.listening.ListeningService
import io.github.flongo82.ogion.recording.NoteActionReceiver
import io.github.flongo82.ogion.recording.VoiceNotes
import java.io.File

/** Ogion's notifications: the ongoing listening one and the alerts. */
object Notifications {
    const val LISTENING_ID = 1
    private const val ALERT_ID = 2
    private const val RESUME_ID = 3
    private const val ERROR_ID = 4

    private const val CHANNEL_LISTENING = "listening"
    private const val CHANNEL_ALERTS = "alerts"
    private const val ALERT_TIMEOUT_MS = 15_000L

    private fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_LISTENING, context.getString(R.string.channel_listening),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
        // Prominent, mute alerts: Ogion decides the vibration; a sound would end up in the voice note.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS, context.getString(R.string.channel_alerts),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun listening(context: Context): Notification {
        ensureChannels(context)
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, ListeningService::class.java).setAction(ListeningService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.listening_title))
            .setContentText(context.getString(R.string.listening_text))
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(R.string.action_stop), stop)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun showAlert(context: Context, title: String, text: String?) = notify(
        context, ALERT_ID,
        builder(context, title, text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(ALERT_TIMEOUT_MS),
    )

    /** After a reboot Android does not let the microphone open on its own: just tap here. */
    fun showResume(context: Context) = notify(
        context, RESUME_ID,
        builder(
            context, context.getString(R.string.resume_title), context.getString(R.string.resume_text),
        ),
    )

    fun showError(context: Context, message: String) = notify(
        context, ERROR_ID,
        builder(context, context.getString(R.string.error_title), message),
    )

    /** A freshly recorded voice note, with a few seconds to cancel it. */
    fun showNote(context: Context, note: VoiceNotes.Note) {
        val id = noteId(note.file)
        val cancel = PendingIntent.getBroadcast(
            context, id,
            Intent(context, NoteActionReceiver::class.java)
                .setAction(NoteActionReceiver.ACTION_CANCEL)
                .putExtra(NoteActionReceiver.EXTRA_NAME, note.file.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val seconds = (note.durationMs + 500) / 1000
        notify(
            context, id,
            builder(
                context,
                context.getString(R.string.note_title, note.agent.displayName, seconds / 60, seconds % 60),
                context.getString(R.string.note_text),
            )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(0, context.getString(R.string.note_cancel), cancel)
                .setTimeoutAfter(VoiceNotes.GRACE_MS),
        )
    }

    /** A voice note Telegram did not accept: it can be sent again from the screen. */
    fun showSendFailed(context: Context, note: VoiceNotes.Note, reason: String) = notify(
        context, noteId(note.file),
        builder(
            context,
            context.getString(R.string.send_failed_title, note.agent.displayName),
            context.getString(R.string.send_failed_text, reason),
        ),
    )

    fun cancelNote(context: Context, file: File) {
        NotificationManagerCompat.from(context).cancel(noteId(file))
    }

    /** Each voice note gets its own notification, with a number far from the fixed ones above. */
    private fun noteId(file: File) = 1000 + (file.name.hashCode() and 0xFFFFF)

    private fun builder(context: Context, title: String, text: String?): NotificationCompat.Builder {
        ensureChannels(context)
        return NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .apply { if (text != null) setContentText(text) }
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
    }

    private fun notify(context: Context, id: Int, builder: NotificationCompat.Builder) {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (allowed) NotificationManagerCompat.from(context).notify(id, builder.build())
    }
}

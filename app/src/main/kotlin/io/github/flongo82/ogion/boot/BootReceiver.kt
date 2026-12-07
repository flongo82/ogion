package io.github.flongo82.ogion.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.flongo82.ogion.Prefs
import io.github.flongo82.ogion.notifications.Notifications

/**
 * At boot. Since Android 15 an app cannot reopen the microphone on its own after a reboot: if
 * listening was on, Ogion leaves a notification to tap to resume it.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.listeningWanted(context)) {
            Notifications.showResume(context)
        }
    }
}

package io.github.flongo82.ogion.agents

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.wakeword.Detection

/** What Ogion does when it hears an agent's name. */
object Reactions {

    fun onCalled(context: Context, detection: Detection, voice: Voice?) {
        OgionState.addCall(detection)
        vibrate(context, detection.agent)
        voice?.say(detection.agent, context.resources.getStringArray(replies(detection.agent)).random())
        when (detection.agent) {
            // Stage 2: only an alert for now; recording the voice note comes with stage 3.
            Agent.SAZED -> Notifications.showAlert(
                context,
                context.getString(R.string.alert_sazed_heard),
                context.getString(R.string.alert_sazed_heard_text),
            )
            Agent.BARTIMAEUS -> Notifications.showAlert(
                context,
                context.getString(R.string.alert_bartimaeus_not_connected),
                null,
            )
        }
    }

    private fun replies(agent: Agent): Int = when (agent) {
        Agent.SAZED -> R.array.reply_sazed
        Agent.BARTIMAEUS -> R.array.reply_bartimaeus
    }

    /** One short vibration for Sazed, two for Bartimaeus: you can tell who answered even with the screen off. */
    private fun vibrate(context: Context, agent: Agent) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        val effect = when (agent) {
            Agent.SAZED -> VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE)
            Agent.BARTIMAEUS -> VibrationEffect.createWaveform(longArrayOf(0, 90, 110, 90), -1)
        }
        vibrator.vibrate(effect)
    }
}

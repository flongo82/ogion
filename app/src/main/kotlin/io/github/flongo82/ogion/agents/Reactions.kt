package io.github.flongo82.ogion.agents

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.wakeword.CallPath
import io.github.flongo82.ogion.wakeword.Detection

/** What Ogion does when it hears an agent's name and when the message ends. */
object Reactions {

    /**
     * Vibrates and answers: with a pause the agent speaks; without a pause a sound is enough, so
     * as not to cover whoever is speaking. Bartimaeus, until it is connected, always says aloud
     * that it is not.
     */
    fun onCalled(context: Context, detection: Detection, voice: Voice?, chime: Chime) {
        val agent = detection.agent
        OgionState.addCall(detection)
        vibrate(context, agent)
        if (agent.connected && detection.path == CallPath.CONTINUOUS) {
            chime.listening(agent)
        } else {
            voice?.say(agent, pick(context, replies(agent)))
        }
        if (!agent.connected) {
            Notifications.showAlert(context, context.getString(R.string.alert_bartimaeus_not_connected), null)
        }
    }

    /** The message is recorded: the agent confirms aloud; without a voice, two falling notes. */
    fun onRecorded(context: Context, agent: Agent, voice: Voice?, chime: Chime) {
        val phrases = recorded(agent)
        if (phrases == null || voice?.say(agent, pick(context, phrases)) != true) chime.recorded()
    }

    /** No message arrived after the call: the agent says so; without a voice, one low note. */
    fun onNothing(context: Context, agent: Agent, voice: Voice?, chime: Chime) {
        val phrases = nothing(agent)
        if (phrases == null || voice?.say(agent, pick(context, phrases)) != true) chime.nothing()
    }

    /** The last phrase said for each list, so as not to repeat the same one twice in a row. */
    private val lastPicked = mutableMapOf<Int, Int>()

    private fun pick(context: Context, array: Int): String {
        val phrases = context.resources.getStringArray(array)
        val choices = phrases.indices.filter { it != lastPicked[array] }.ifEmpty { phrases.indices.toList() }
        return phrases[choices.random().also { lastPicked[array] = it }]
    }

    private fun recorded(agent: Agent): Int? = when (agent) {
        Agent.SAZED -> R.array.recorded_sazed
        Agent.BARTIMAEUS -> null
    }

    private fun nothing(agent: Agent): Int? = when (agent) {
        Agent.SAZED -> R.array.nothing_sazed
        Agent.BARTIMAEUS -> null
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

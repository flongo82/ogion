package io.github.flongo82.ogion.agents

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.link.LinkFailure
import io.github.flongo82.ogion.link.Reply
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.wakeword.CallPath
import io.github.flongo82.ogion.wakeword.Detection

/** What Ogion does when it hears an agent's name and when the message ends. */
object Reactions {

    /**
     * Vibrates and answers: with a pause the agent speaks; without a pause a sound is enough,
     * so as not to cover whoever is speaking. Bartimaeus, if it is not connected, always says
     * aloud that it is not. With [patient] the spoken reply waits a moment before being heard:
     * some voice was heard after the name, and if the message is already being said Ogion has
     * time to silence the reply before it covers the message.
     *
     * Without a pause, to an agent that listens while you speak ([live]), not even the sound:
     * it would arrive a second after the name, over the command, and the agent would hear it
     * together with the voice (on 2026-12-10 "Spegni la luce grande" became
     * "Penny la dusce grande"). The vibration is enough.
     */
    fun onCalled(
        context: Context, detection: Detection, voice: Voice?, chime: Chime,
        patient: Boolean = false, live: Boolean = false,
    ) {
        val agent = detection.agent
        OgionState.addCall(detection)
        vibrate(context, agent)
        when {
            agent.connected && detection.path == CallPath.CONTINUOUS -> if (!live) chime.listening(agent)
            else -> voice?.say(agent, pick(context, replies(agent)), lead = patient)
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

    /**
     * The agent's reply: its voice, if it sent it (not yet: for now only the text), otherwise the
     * text read by text-to-speech. True if the agent started speaking. If the agent has nothing
     * to say (it happens, for example after a "no") it stays silent: the end-of-phrase sound has
     * already said that the voice reached it. If there is no text-to-speech, the end sound in
     * place of the reply.
     */
    fun onReply(context: Context, agent: Agent, reply: Reply, voice: Voice?, chime: Chime): Boolean {
        val text = reply.text?.trim().orEmpty()
        if (text.isEmpty()) return false
        if (voice?.say(agent, text, lead = true) == true) return true
        chime.recorded()
        return false
    }

    /**
     * The exchange with the agent failed: a short phrase; the details stay in the log. If the
     * agent cannot be reached or does not answer, a sound is enough: it also happens after a
     * false alarm, and Ogion must not start talking on its own in the middle of a conversation.
     */
    fun onFailure(context: Context, agent: Agent, reason: LinkFailure.Reason, voice: Voice?, chime: Chime) {
        val phrase = when (reason) {
            LinkFailure.Reason.UNREACHABLE, LinkFailure.Reason.TIMEOUT -> return chime.unanswered()
            LinkFailure.Reason.REFUSED -> R.string.link_refused
            LinkFailure.Reason.NOT_UNDERSTOOD -> R.string.link_not_understood
            LinkFailure.Reason.AGENT -> R.string.link_agent
        }
        if (voice?.say(agent, context.getString(phrase), lead = true) != true) chime.nothing()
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
        Agent.BARTIMAEUS -> if (agent.connected) R.array.reply_bartimaeus_ready else R.array.reply_bartimaeus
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

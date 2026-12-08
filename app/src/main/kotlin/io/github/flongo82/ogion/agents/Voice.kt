package io.github.flongo82.ogion.agents

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as TtsVoice
import android.util.Log
import io.github.flongo82.ogion.link.Links
import java.util.Locale

/**
 * The voice the agents answer with when called: Android's text-to-speech (Google's on the
 * S22), with voices that work on the phone without a network. Each agent has its own voice
 * and tone. While it speaks it lowers the music, if there is any.
 */
class Voice(context: Context) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    @Volatile private var ready = false
    @Volatile private var speaking = false
    @Volatile private var quietSince = 0L
    @Volatile private var voices: Map<Agent, TtsVoice> = emptyMap()

    /** When the last phrase was heard starting (elapsedRealtime): to measure reply times. */
    @Volatile var startedAt = 0L
        private set

    private val tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }

    private fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "Text-to-speech not available ($status)")
            return
        }
        val language = tts.setLanguage(LOCALE)
        if (language < TextToSpeech.LANG_AVAILABLE) {
            Log.w(TAG, "No voice for $LOCALE in text-to-speech ($language)")
            return
        }
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                startedAt = SystemClock.elapsedRealtime()
            }
            override fun onDone(utteranceId: String?) = finished()
            override fun onError(utteranceId: String?, errorCode: Int) = finished()
            @Deprecated("Replaced by onError(utteranceId, errorCode)")
            override fun onError(utteranceId: String?) = finished()
        })
        val italian = tts.voices.orEmpty().filter { it.locale.language == LOCALE.language }
        Log.i(TAG, "Text-to-speech ${tts.defaultEngine}, voice ${tts.voice?.name}; $LOCALE voices: " +
            italian.joinToString { it.name + if (it.isNetworkConnectionRequired) " (network)" else "" })
        voices = Agent.entries.mapNotNull { agent ->
            italian.firstOrNull { it.name == voiceName(agent) && !it.isNetworkConnectionRequired }?.let { agent to it }
        }.toMap()
        ready = true
    }

    /**
     * True while an agent is speaking and for a moment after: the mic also hears its voice,
     * and listening must ignore it.
     */
    val isBusy: Boolean
        get() = speaking || SystemClock.elapsedRealtime() - quietSince < ECHO_MS

    /**
     * Makes the agent say [text], interrupting a reply in progress. True if it started
     * speaking; false if text-to-speech is missing or rejects the phrase.
     */
    fun say(agent: Agent, text: String): Boolean {
        if (!ready) return false
        speaking = true
        audio.requestAudioFocus(focus)
        val (pitch, rate) = tone(agent)
        voices[agent]?.let { tts.voice = it }
        tts.setPitch(pitch)
        tts.setSpeechRate(rate)
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID) != TextToSpeech.SUCCESS) {
            finished()
            return false
        }
        return true
    }

    /** Google's voice for the agent, if the phone has it; otherwise the default one. */
    private fun voiceName(agent: Agent): String = when (agent) {
        Agent.SAZED -> "it-it-x-itd-local"
        Agent.BARTIMAEUS -> "it-it-x-itd-local"
    }

    /**
     * Pitch and speed of the voice: Sazed deep and calm; Bartimaeus higher and quicker, like
     * the Egyptian boy whose appearance he loves to take.
     */
    private fun tone(agent: Agent): Pair<Float, Float> = when (agent) {
        Agent.SAZED -> 0.85f to 0.9f
        Agent.BARTIMAEUS -> 1.1f to 1.1f
    }

    private fun finished() {
        quietSince = SystemClock.elapsedRealtime()
        speaking = false
        audio.abandonAudioFocusRequest(focus)
    }

    override fun close() {
        ready = false
        tts.stop()
        tts.shutdown()
        finished()
    }

    private companion object {
        const val TAG = "Ogion"
        const val UTTERANCE_ID = "reply"
        /** The language of Ogion and of the agents' replies: Italian, unless configured otherwise. */
        val LOCALE: Locale = Locale.forLanguageTag(Links.REPLY_LANGUAGE)
        /** How long to ignore the mic after the reply ends, because of the room's echo. */
        const val ECHO_MS = 400L
    }
}

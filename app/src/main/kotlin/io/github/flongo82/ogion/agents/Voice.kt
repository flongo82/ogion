package io.github.flongo82.ogion.agents

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as TtsVoice
import android.util.Log
import io.github.flongo82.ogion.link.Links
import java.io.File
import java.util.Locale

/**
 * The voice the agents answer with when called: Android's text-to-speech (Google's on the S22),
 * with voices that work on the phone without a network. Each agent has its own voice and tone.
 * While it speaks it lowers the music, if there is any.
 *
 * Before each phrase it plays a bit of real silence on the same output, so that the audio output
 * (the speaker, or the Bluetooth headphones) is awake when the phrase starts. For the agents'
 * replies, which arrive after you have spoken, the phrase also waits [LEAD_MS]: without it, you
 * heard "bene, non faccio niente" instead of "va bene, non faccio niente": Samsung turns off the
 * top speaker for Ogion's short sounds and turns it back on for the voice, and turning it back on
 * fell on the start of the phrase. While waiting for the reply, [prepare] wakes the output in
 * advance, and the phrase waits only for what is left of [LEAD_MS]. The replies to the call
 * ("Dimmi.") do not wait: whoever calls wants to hear them right away.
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
    /** The silence that wakes the audio output before the phrase. */
    private var warmUp: AudioTrack? = null
    /** Phrases are counted: the events of a phrase interrupted by the next one no longer count. */
    private var said = 0
    @Volatile private var currentId = ""
    /** When the last phrase was requested (elapsedRealtime). */
    @Volatile private var saidAt = 0L
    /** When the silence that wakes the output while waiting for a reply started ([prepare]); 0 if none. */
    private var preparedAt = 0L
    /** When text-to-speech last worked without speaking ([warmEngine]). */
    private var warmedAt = 0L
    /** Where the phrase synthesized to warm up the voice goes: it is of no use, it gets overwritten. */
    private val warmFile = File(context.cacheDir, "warm-voice.wav")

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
            // Only the phrase in progress counts, not the silence before it nor an interrupted phrase.
            override fun onStart(utteranceId: String?) {
                if (utteranceId == currentId) startedAt = SystemClock.elapsedRealtime()
            }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == currentId) finished()
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == currentId) finished()
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == currentId) finished()
            }
            @Deprecated("Replaced by onError(utteranceId, errorCode)")
            override fun onError(utteranceId: String?) {
                if (utteranceId == currentId) finished()
            }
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

    /** True while an agent is speaking, without the echo wait of [isBusy]. */
    val isSpeaking: Boolean get() = speaking

    /**
     * True if a phrase was requested but cannot be heard yet (the output is waking up): the mic
     * hears nothing of the agent yet, and whoever is speaking is speaking alone.
     */
    val isPending: Boolean
        get() = speaking && startedAt < saidAt

    /**
     * Makes the agent say [text], interrupting a reply in progress. True if it started speaking;
     * false if text-to-speech is missing or rejects the phrase. With [lead] the phrase waits
     * [LEAD_MS] while the audio output wakes up.
     */
    @Synchronized
    fun say(agent: Agent, text: String, lead: Boolean = false): Boolean {
        if (!ready) return false
        val id = "$UTTERANCE_ID-${++said}"
        currentId = id
        saidAt = SystemClock.elapsedRealtime()
        speaking = true
        val granted = audio.requestAudioFocus(focus)
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) Log.w(TAG, "Audio focus not granted ($granted): speaking anyway")
        // If the output was woken while waiting for the reply, its silence is still playing.
        val sincePrepared = if (preparedAt > 0) saidAt - preparedAt else Long.MAX_VALUE
        val prepared = sincePrepared < PREPARE_MS
        preparedAt = 0
        if (!prepared) warmUp(WARM_UP_MS)
        val leadMs = when {
            !lead -> 0L
            prepared -> (LEAD_MS - sincePrepared).coerceAtLeast(0)
            else -> LEAD_MS
        }
        Log.i(TAG, "Voice: " + (if (prepared) "output woken $sincePrepared ms earlier, " else "") + "wait $leadMs ms")
        val (pitch, rate) = tone(agent)
        voices[agent]?.let { tts.voice = it }
        tts.setPitch(pitch)
        tts.setSpeechRate(rate)
        // With the wait, text-to-speech waits in silence while the output wakes up, then speaks.
        if (leadMs > 0) tts.playSilentUtterance(leadMs, TextToSpeech.QUEUE_FLUSH, SILENCE_ID)
        val queue = if (leadMs > 0) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH
        if (tts.speak(text, queue, null, id) != TextToSpeech.SUCCESS) {
            finished()
            return false
        }
        return true
    }

    /**
     * Wakes the audio output while waiting for an agent's reply (Home Assistant takes from a few
     * milliseconds to almost 8 seconds): when the reply arrives, the voice starts right away.
     */
    @Synchronized
    fun prepare() {
        if (!ready || speaking) return
        val now = SystemClock.elapsedRealtime()
        // Already awake (the agent heard the end of the phrase before Ogion): that is enough.
        if (preparedAt > 0 && now - preparedAt < PREPARE_MS - PREPARE_MARGIN_MS) return
        preparedAt = now
        warmUp(PREPARE_MS.toInt())
    }

    /**
     * Warms up Google's voice while waiting for an agent's reply: it makes it work on one word,
     * into a file, without playing. After an hour without speaking the first phrase took 600 ms
     * just to be synthesized (on 2026-12-09). If the voice has spoken or worked recently it does
     * nothing; if the reply arrives while it is still working, the real phrase interrupts it.
     */
    @Synchronized
    fun warmEngine(agent: Agent) {
        if (!ready || speaking) return
        val now = SystemClock.elapsedRealtime()
        if (now - maxOf(saidAt, warmedAt) < WARM_ENGINE_AFTER_MS) return
        warmedAt = now
        voices[agent]?.let { tts.voice = it }
        val result = tts.synthesizeToFile(WARM_ENGINE_TEXT, null, warmFile, "$WARM_ENGINE_ID-$now")
        Log.i(TAG, "Voice warmed up" + if (result == TextToSpeech.SUCCESS) "" else ": refused ($result)")
    }

    /** Silences the agent, even if the phrase has not started yet. */
    @Synchronized
    fun stop() {
        currentId = ""
        tts.stop()
        warmUp?.release()
        warmUp = null
        preparedAt = 0
        if (speaking) finished()
    }

    /**
     * Plays [ms] of silence (zero samples) with the same attributes as the voice, so on the same
     * output: text-to-speech silence alone is not enough, because it sends nothing to the output
     * and leaves it asleep. The silence is a [WARM_UP_MS] chunk repeated: a four-second chunk
     * took almost 300 ms to prepare.
     */
    @Synchronized
    private fun warmUp(ms: Int) {
        warmUp?.release()
        val samples = WARM_UP_RATE * WARM_UP_MS / 1000
        val repeats = (ms + WARM_UP_MS - 1) / WARM_UP_MS - 1
        warmUp = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(WARM_UP_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples * 2)
                .build()
                .apply {
                    write(ShortArray(samples), 0, samples)
                    if (repeats > 0) setLoopPoints(0, samples, repeats)
                    play()
                }
        }.onFailure { Log.w(TAG, "Silence before the voice not played", it) }.getOrNull()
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
        synchronized(this) {
            warmUp?.release()
            warmUp = null
        }
    }

    private companion object {
        const val TAG = "Ogion"
        const val UTTERANCE_ID = "reply"
        const val SILENCE_ID = "silence"
        /** The silence before each phrase, while the audio output wakes up. */
        const val LEAD_MS = 300L
        /** The real silence played meanwhile: a bit longer, so that the phrase starts before it ends. */
        const val WARM_UP_MS = 500
        /**
         * How long to keep the output awake while waiting for a reply: more than Home Assistant
         * takes. It was 4 s; on 2026-12-09 two replies arrived after 5.3 and 7.6 s.
         */
        const val PREPARE_MS = 10_000L
        /** A wake-up already in progress is enough if at least this much of it is left. */
        const val PREPARE_MARGIN_MS = 1_000L
        const val WARM_UP_RATE = 24_000
        /** After how long Google's voice needs warming up again: if it worked recently, it is ready. */
        const val WARM_ENGINE_AFTER_MS = 30_000L
        const val WARM_ENGINE_TEXT = "Sì."
        const val WARM_ENGINE_ID = "warm"
        /** The language of Ogion and of the agents' replies: Italian, unless configured otherwise. */
        val LOCALE: Locale = Locale.forLanguageTag(Links.REPLY_LANGUAGE)
        /** How long to ignore the mic after the reply ends, because of the room's echo. */
        const val ECHO_MS = 400L
    }
}

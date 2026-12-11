package io.github.flongo82.ogion.agents

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import io.github.flongo82.ogion.link.Expects
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Ogion's short sounds, generated on the fly: no audio files. Soft notes, with a faded attack
 * and tail, at low volume because they also end up in the voice note.
 */
class Chime : AutoCloseable {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @Volatile private var busyUntil = 0L

    /** The sounds in progress, with the time they end: a new one waits for the last one to end. */
    private val tracks = ArrayDeque<Pair<AudioTrack, Long>>()

    /** True while it plays and for a moment after, like [Voice.isBusy]. */
    val isBusy: Boolean get() = SystemClock.elapsedRealtime() < busyUntil

    /** A sound that started: its notes (0 is a rest), its length and how soon it starts, after those queued. */
    class Played(val notes: List<Double>, val lengthMs: Int, val delayMs: Int)

    /**
     * The last sound started, to recognize it in the mic (see ChimeEcho): it reaches the mic late,
     * and by a varying amount, so the clock is not enough to keep it out of the audio sent to the
     * agents.
     */
    @Volatile var lastPlayed: Played? = null
        private set

    /** I'm listening: two rising notes, higher for Bartimaeus. */
    fun listening(agent: Agent) = play(
        when (agent) {
            Agent.SAZED -> listOf(659.3, 880.0)
            Agent.BARTIMAEUS -> listOf(880.0, 1174.7)
        },
    )

    /** The mic reopened to answer the agent, without saying the name: the sound from [reopenSound], if any. */
    fun reopened(agent: Agent, expects: Expects?) {
        val sound = reopenSound(agent, expects) ?: return
        play(sound.notes, sound.noteMs)
    }

    /** A sound: its notes (0 is a rest) and how long each one lasts. */
    class Sound(val notes: List<Double>, val noteMs: Int)

    /** Message recorded: two falling notes. */
    fun recorded() = play(listOf(880.0, 659.3))

    /** I heard nothing: one low note. */
    fun nothing() = play(listOf(440.0), noteMs = 160)

    /** The agent does not answer: two low falling notes. */
    fun unanswered() = play(listOf(440.0, 349.2))

    /**
     * Plays [notes]. If a sound is still playing it does not interrupt it: the new one starts
     * with the silence left until its end (it happens when the agent does not answer, right
     * after the call sound).
     */
    @Synchronized
    private fun play(notes: List<Double>, noteMs: Int = NOTE_MS) {
        val now = SystemClock.elapsedRealtime()
        while (tracks.isNotEmpty() && tracks.first().second <= now) tracks.removeFirst().first.release()
        val waitSamples = ((tracks.lastOrNull()?.second ?: now) - now).toInt() * RATE / 1000
        val samplesPerNote = RATE * noteMs / 1000
        val pcm = ShortArray(waitSamples + samplesPerNote * notes.size)
        notes.forEachIndexed { n, frequency ->
            for (i in 0 until samplesPerNote) {
                val fade = min(1.0, min(i, samplesPerNote - i) / (RATE * FADE_MS / 1000.0))
                pcm[waitSamples + n * samplesPerNote + i] =
                    (sin(2 * PI * frequency * i / RATE) * fade * VOLUME * Short.MAX_VALUE).toInt().toShort()
            }
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
            .apply {
                write(pcm, 0, pcm.size)
                play()
            }
        val end = now + pcm.size * 1000L / RATE
        lastPlayed = Played(notes, noteMs * notes.size, waitSamples * 1000 / RATE)
        tracks.addLast(track to end)
        busyUntil = end + ECHO_MS
    }

    @Synchronized
    override fun close() {
        tracks.forEach { it.first.release() }
        tracks.clear()
    }

    internal companion object {
        private const val RATE = 24_000
        private const val NOTE_MS = 90
        /** A rest between notes: a sine at zero frequency is silence. */
        private const val REST = 0.0
        private const val FADE_MS = 15
        private const val VOLUME = 0.25
        private const val ECHO_MS = 300L

        /**
         * The sound of the mic reopening to answer the agent, without saying the name; null if there
         * is none. For Sazed a single note, the highest of the call's notes, if it expects a yes or a
         * no; two short notes repeated if it expects any reply: different from the call, so that you
         * know the name is not needed.
         *
         * For Bartimaeus nothing, neither after "Confermi?" nor after the other questions: the
         * question already says it. On 2026-12-10 and 2026-12-11 the chime reached the mic just as you
         * started to reply, and the start of the reply was lost or mixed up with it ("Grazie." for
         * "sì" or for "lascia stare", "nulla" for "annulla"). Francesco's choice, 2026-12-11.
         */
        internal fun reopenSound(agent: Agent, expects: Expects?): Sound? = when (agent) {
            Agent.SAZED -> if (expects == Expects.YES_NO) Sound(listOf(880.0), NOTE_MS) else Sound(listOf(880.0, REST, 880.0), 60)
            Agent.BARTIMAEUS -> null
        }
    }
}

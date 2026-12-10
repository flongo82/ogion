package io.github.flongo82.ogion.agents

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import io.github.flongo82.ogion.link.Expects
import io.github.flongo82.ogion.listening.ChimeEcho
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

    @Volatile private var soundingUntil = 0L

    /**
     * True while the mic can still hear the sound itself: from the start to the end, plus the
     * latency of the audio output and input. What the mic hears meanwhile must not be sent to
     * any agent.
     */
    val isSounding: Boolean get() = SystemClock.elapsedRealtime() < soundingUntil

    /** The notes of the last sound and when it started: to recognize it in the mic. */
    @Volatile private var lastNotes: List<Double> = emptyList()
    @Volatile private var lastStart = 0L

    /**
     * True if Ogion's last sound can be heard in [samples], mic audio. The sound reaches the mic
     * late, and by a varying amount; that is why [isSounding] is not enough.
     */
    fun heardIn(samples: ShortArray, count: Int): Boolean =
        SystemClock.elapsedRealtime() - lastStart < LISTEN_FOR_MS && ChimeEcho.heard(samples, count, lastNotes)

    /** I'm listening: two rising notes, higher for Bartimaeus. */
    fun listening(agent: Agent) = play(
        when (agent) {
            Agent.SAZED -> listOf(659.3, 880.0)
            Agent.BARTIMAEUS -> listOf(880.0, 1174.7)
        },
    )

    /**
     * The mic reopened to answer the agent, without saying the name: a single note, the highest of
     * the call's notes, if it expects a yes or a no; two short notes repeated if it expects any
     * reply. Different from the call, so that you know the name is not needed.
     */
    fun reopened(agent: Agent, expects: Expects?) {
        val high = when (agent) {
            Agent.SAZED -> 880.0
            Agent.BARTIMAEUS -> 1174.7
        }
        if (expects == Expects.YES_NO) play(listOf(high)) else play(listOf(high, REST, high), noteMs = 60)
    }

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
        lastNotes = notes.filter { it != REST }.distinct()
        lastStart = end - samplesPerNote * notes.size * 1000L / RATE
        tracks.addLast(track to end)
        busyUntil = end + ECHO_MS
        soundingUntil = end + SOUNDING_TAIL_MS
    }

    @Synchronized
    override fun close() {
        tracks.forEach { it.first.release() }
        tracks.clear()
    }

    private companion object {
        const val RATE = 24_000
        const val NOTE_MS = 90
        /** A rest between notes: a sine at zero frequency is silence. */
        const val REST = 0.0
        const val FADE_MS = 15
        const val VOLUME = 0.25
        const val ECHO_MS = 300L
        /** After the end of the sound: the latency of the speaker and the mic, plus one listening chunk. */
        const val SOUNDING_TAIL_MS = 200L
        /** How long after a sound starts to look for it in the mic: the longest latency seen, plus the sound. */
        const val LISTEN_FOR_MS = 800L
    }
}

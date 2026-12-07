package io.github.flongo82.ogion.agents

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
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
    private var track: AudioTrack? = null

    /** True while it plays and for a moment after, like [Voice.isBusy]. */
    val isBusy: Boolean get() = SystemClock.elapsedRealtime() < busyUntil

    /** I'm listening: two rising notes, higher for Bartimaeus. */
    fun listening(agent: Agent) = play(
        when (agent) {
            Agent.SAZED -> listOf(659.3, 880.0)
            Agent.BARTIMAEUS -> listOf(880.0, 1174.7)
        },
    )

    /** Message recorded: two falling notes. */
    fun recorded() = play(listOf(880.0, 659.3))

    /** I heard nothing: one low note. */
    fun nothing() = play(listOf(440.0), noteMs = 160)

    @Synchronized
    private fun play(notes: List<Double>, noteMs: Int = NOTE_MS) {
        val samplesPerNote = RATE * noteMs / 1000
        val pcm = ShortArray(samplesPerNote * notes.size)
        notes.forEachIndexed { n, frequency ->
            for (i in 0 until samplesPerNote) {
                val fade = min(1.0, min(i, samplesPerNote - i) / (RATE * FADE_MS / 1000.0))
                pcm[n * samplesPerNote + i] = (sin(2 * PI * frequency * i / RATE) * fade * VOLUME * Short.MAX_VALUE).toInt().toShort()
            }
        }
        track?.release()
        track = AudioTrack.Builder()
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
        busyUntil = SystemClock.elapsedRealtime() + pcm.size * 1000L / RATE + ECHO_MS
    }

    @Synchronized
    override fun close() {
        track?.release()
        track = null
    }

    private companion object {
        const val RATE = 24_000
        const val NOTE_MS = 90
        const val FADE_MS = 15
        const val VOLUME = 0.25
        const val ECHO_MS = 300L
    }
}

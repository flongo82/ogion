package io.github.flongo82.ogion.listening

import io.github.flongo82.ogion.listening.TestAudio.plus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class ChimeEchoTest {
    private val random = Random(7)
    private val reopen = listOf(1174.7)

    private fun tone(ms: Int, frequency: Double, level: Int = 4000) = ShortArray(SAMPLE_RATE * ms / 1000) { i ->
        (level * sin(2 * PI * frequency * i / SAMPLE_RATE) + random.nextInt(-60, 61)).toInt().toShort()
    }

    @Test
    fun `hears the chime even if it fills only part of the chunk`() {
        val chunk = TestAudio.noise(40) + tone(60, 1174.7)
        assertTrue(ChimeEcho.heard(chunk, chunk.size, reopen))
    }

    @Test
    fun `voice and room background are not a chime`() {
        val voice = TestAudio.voice(100)
        assertFalse(ChimeEcho.heard(voice, voice.size, reopen))
        val noise = TestAudio.noise(100, level = 3000)
        assertFalse(ChimeEcho.heard(noise, noise.size, reopen))
        // An Ogion chime that is too quiet: it is the tail, it does not count.
        val faint = tone(100, 1174.7, level = 150)
        assertFalse(ChimeEcho.heard(faint, faint.size, reopen))
    }

    @Test
    fun `looks only for the notes of the sound just played`() {
        val chunk = tone(100, 440.0)
        assertFalse(ChimeEcho.heard(chunk, chunk.size, reopen))
        assertTrue(ChimeEcho.heard(chunk, chunk.size, listOf(440.0, 349.2)))
        assertFalse(ChimeEcho.heard(chunk, chunk.size, emptyList()))
    }
}

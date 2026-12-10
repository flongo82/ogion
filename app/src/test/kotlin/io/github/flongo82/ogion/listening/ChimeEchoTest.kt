package io.github.flongo82.ogion.listening

import io.github.flongo82.ogion.listening.TestAudio.plus
import org.junit.Assert.assertEquals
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

    private fun samples(ms: Int) = SAMPLE_RATE * ms / 1000

    /** A ChimeEcho that expects Bartimaeus's reopen chime, 90 ms long. */
    private fun echo(notes: List<Double> = reopen, lengthMs: Int = 90) = ChimeEcho().apply { expect(notes, lengthMs) }

    /** How far the chime reaches in each 100 ms chunk of [audio]. */
    private fun ends(echo: ChimeEcho, audio: ShortArray): List<Int> =
        TestAudio.chunks(audio).map { echo.end(it, it.size) }

    @Test
    fun `finds where the chime ends even inside a chunk`() {
        val chunk = TestAudio.noise(20) + tone(60, 1174.7) + TestAudio.noise(20)
        val end = echo().end(chunk, chunk.size)
        assertTrue("fine a ${end * 1000 / SAMPLE_RATE} ms", end in samples(75)..samples(90))
    }

    @Test
    fun `the voice right after the chime stays whole`() {
        // On 2026-12-10: a "sì" said right after the chime ended lost its start, and Home Assistant
        // understood "Grazie".
        val chunk = TestAudio.noise(10) + tone(50, 1174.7) + TestAudio.voice(40)
        val end = echo().end(chunk, chunk.size)
        assertTrue("fine a ${end * 1000 / SAMPLE_RATE} ms", end in samples(55)..samples(65))
    }

    @Test
    fun `the chime tail in the next chunk is removed, the voice is not`() {
        val audio = TestAudio.noise(60) + tone(90, 1174.7) + tone(30, 1174.7, level = 1500) + TestAudio.voice(220)
        val ends = ends(echo(), audio)
        assertEquals(samples(100), ends[0])
        assertTrue("fine a ${ends[1] * 1000 / SAMPLE_RATE} ms", ends[1] in samples(75)..samples(85))
        assertEquals(0, ends[2])
    }

    @Test
    fun `a vowel that resembles the chime does not eat the voice`() {
        // A long sound at the same pitch: after the chime and its tail it is voice, though similar.
        val audio = TestAudio.noise(50) + tone(450, 1174.7)
        val cut = ends(echo(), audio).withIndex().filter { it.value > 0 }.maxOf { it.index * samples(100) + it.value }
        assertTrue("cut up to ${cut * 1000 / SAMPLE_RATE} ms", cut <= samples(50 + 90 + ChimeEcho.TAIL_MS))
    }

    @Test
    fun `voice and room background are not a chime`() {
        val audio = TestAudio.voice(300) + TestAudio.noise(100, level = 3000) + tone(100, 1174.7, level = 150)
        assertEquals(listOf(0, 0, 0, 0, 0), ends(echo(), audio))
    }

    @Test
    fun `looks only for the notes of the sound just played, and briefly`() {
        val chunk = tone(100, 440.0)
        assertEquals(0, echo().end(chunk, chunk.size))
        assertEquals(chunk.size, echo(listOf(440.0, 349.2)).end(chunk, chunk.size))
        assertEquals(0, ChimeEcho().end(chunk, chunk.size))
        // Once the time in which it can reach the mic has passed, the same note is something else.
        val late = echo()
        val quiet = TestAudio.noise(1000)
        ends(late, quiet)
        val note = tone(100, 1174.7)
        assertEquals(0, late.end(note, note.size))
    }
}

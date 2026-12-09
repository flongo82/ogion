package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.listening.TestAudio.noise
import io.github.flongo82.ogion.listening.TestAudio.plus
import io.github.flongo82.ogion.listening.TestAudio.voice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameEndTest {
    /** The vowels are a note ([voice]), the "s" a loud hiss, the silence a faint hiss. */
    private fun hiss(ms: Int) = noise(ms, level = 500)
    private fun silence(ms: Int) = noise(ms, level = 60)
    private fun sample(ms: Int) = SAMPLE_RATE * ms / 1000
    /** The background noise of the fake room, as [io.github.flongo82.ogion.listening.SpeechGate] would measure it. */
    private val floor = 60.0

    private fun assertNear(expectedMs: Int, actual: Int) =
        assertEquals("start of the message", sample(expectedMs).toDouble(), actual.toDouble(), NameEnd.FRAME_SAMPLES.toDouble())

    @Test
    fun `continuous, the message starts after the s that Vosk leaves out`() {
        // "bartime" | "u" "s" | "apri": Vosk ends the name at 500 ms, on the vowel.
        val audio = voice(500) + voice(80) + hiss(140) + voice(400)
        assertNear(720, NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `when Vosk also hears the s the end stays there`() {
        val audio = voice(500) + hiss(150) + silence(800)
        assertNear(650, NameEnd.messageStart(audio, sample(680), floor))
    }

    @Test
    fun `if Vosk puts the end in the next word it goes back to the s`() {
        // The s ends at 650 ms and speech starts right away, but Vosk ends the name at 730.
        val audio = voice(500) + hiss(150) + voice(600)
        assertNear(650, NameEnd.messageStart(audio, sample(730), floor))
    }

    @Test
    fun `without an s the end is Vosk's`() {
        val audio = voice(500) + voice(400)
        assertEquals(sample(500), NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `two s joined together, as in Bartimeus spegni, leave the second`() {
        val audio = voice(500) + hiss(300) + voice(300)
        assertNear(700, NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `a noise burst is not an s`() {
        val audio = voice(500) + hiss(20) + voice(400)
        assertEquals(sample(500), NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `a hiss at the level of the background noise is not an s`() {
        val audio = voice(500) + silence(200) + voice(400)
        assertEquals(sample(500), NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `an s far from the name belongs to the message`() {
        // "bartimeo, accendi" with the s of "accendi" almost half a second after the name.
        val audio = voice(500) + voice(450) + hiss(150) + voice(400)
        assertEquals(sample(500), NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `the end never goes outside the audio`() {
        val audio = voice(300)
        assertEquals(audio.size, NameEnd.messageStart(audio, sample(500), floor))
    }

    @Test
    fun `speech has already started if at least 300 ms of voice follow the name`() {
        assertTrue(NameEnd.stillSpeaking(BooleanArray(15) { true }))
        assertTrue(NameEnd.stillSpeaking(BooleanArray(40) { it % 2 == 0 }))
        assertFalse(NameEnd.stillSpeaking(BooleanArray(14) { true } + BooleanArray(30)))
        assertFalse(NameEnd.stillSpeaking(BooleanArray(0)))
    }
}

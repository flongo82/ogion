package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.wakeword.NameCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameCheckTest {
    /**
     * Fake audio in 20 ms stretches: "." silence, "v" voice, "|" marks start and end of the name.
     * Example: "......vv|vvv.v|" = 6 stretches of silence, 2 of voice, then a name of 5 stretches.
     */
    private fun sound(pattern: String): NameCheck.Sound {
        val start = pattern.indexOf('|')
        val end = pattern.lastIndexOf('|') - 1
        val voice = pattern.filter { it != '|' }.map { it == 'v' }.toBooleanArray()
        return NameCheck.Sound(voice, start, end)
    }

    private fun silence(seconds: Double) = ".".repeat((seconds * 50).toInt())
    private fun speech(seconds: Double) = "v".repeat((seconds * 50).toInt())

    @Test
    fun `how much of the name is voice`() {
        assertEquals(1.0, sound("....|vvvv|").voiceFraction, 1e-9)
        assertEquals(0.5, sound("....|v.v.|").voiceFraction, 1e-9)
        assertEquals(0.0, sound("....|....|").voiceFraction, 1e-9)
    }

    @Test
    fun `the silence before the name, even if Vosk makes it start late`() {
        assertEquals(1.0, sound(silence(1.0) + "|vvvv|").silenceBefore, 1e-9)
        // A little voice before the start according to Vosk is still the name.
        assertEquals(1.0, sound(silence(1.0) + speech(0.3) + "|vvvv|").silenceBefore, 1e-9)
        // Speech up to the name: no silence.
        assertEquals(0.0, sound(speech(2.0) + "|vvvv|").silenceBefore, 1e-9)
        // A short pause in the middle of speech.
        assertEquals(0.2, sound(speech(1.0) + silence(0.2) + speech(0.1) + "|vvvv|").silenceBefore, 1e-9)
    }

    @Test
    fun `a very long name is counted only in the last seconds`() {
        // Vosk put "said" on 4 seconds of TV: there is no silence before the end.
        val tv = sound(silence(0.5) + "|" + speech(4.0) + "|")
        assertEquals(0.0, tv.silenceBefore, 1e-9)
        assertEquals(1.0, tv.voiceFraction, 1e-9)
    }

    @Test
    fun `a name that is too faint calls no one`() {
        // At night, in almost silent audio, Vosk heard names that were not there.
        val faint = sound(silence(2.0) + "|.........v|")
        for (agent in Agent.entries) for (path in CallPath.entries) {
            assertEquals(Verdict.TooWeak, NameCheck.verdict(agent, path, faint, "said"))
        }
    }

    @Test
    fun `Sazed with a pause after a silence only needs the full model to hear sei`() {
        val call = sound(silence(0.8) + "|..vvv.vv..|")
        assertTrue(NameCheck.needsTranscript(Agent.SAZED))
        assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, call, "sei zero"))
        assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, call, "said"))
        // On 2026-12-09 silence alone let "città said" and "inizio said" through.
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, call, ""))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, call, "inizia da zero"))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, call, null))
    }

    @Test
    fun `Sazed with a pause in the middle of speech needs the full model's confirmation`() {
        val tv = sound(speech(3.0) + "|vvvvvvvv|")
        assertTrue(NameCheck.needsTranscript(Agent.SAZED))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, tv, "sei"))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, tv, "stai utilizzando lo stesso"))
        assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.SAZED, CallPath.PAUSE, tv, "said"))
    }

    @Test
    fun `Sazed continuous always needs the full model's confirmation`() {
        // The trap phrase "sei zero sette quattro", said after a silence.
        val trap = sound(silence(1.2) + "|vvvvvvvv|")
        assertTrue(NameCheck.needsTranscript(Agent.SAZED))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.CONTINUOUS, trap, "sei zero sette"))
        assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.SAZED, CallPath.CONTINUOUS, trap, null))
        assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.SAZED, CallPath.CONTINUOUS, trap, "sai zed che mi"))
    }

    @Test
    fun `Bartimaeus always needs the full model's confirmation, even after a silence`() {
        val talk = sound(speech(2.0) + "|vvvvvvvv|")
        val call = sound(silence(1.0) + "|vvvvvvvv|")
        assertTrue(NameCheck.needsTranscript(Agent.BARTIMAEUS))
        for (path in CallPath.entries) for (heard in listOf(talk, call)) {
            assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.BARTIMAEUS, path, heard, "bartimeo us"))
            assertEquals(Verdict.Accepted, NameCheck.verdict(Agent.BARTIMAEUS, path, heard, "basti news"))
            // The false alarms of 2026-12-09.
            assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.BARTIMAEUS, path, heard, "divertimento"))
            assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.BARTIMAEUS, path, heard, "sei"))
            assertEquals(Verdict.NotConfirmed, NameCheck.verdict(Agent.BARTIMAEUS, path, heard, null))
        }
    }
}

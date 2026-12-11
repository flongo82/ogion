package io.github.flongo82.ogion.listening

import io.github.flongo82.ogion.listening.TestAudio.plus
import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.recording.CallSession
import io.github.flongo82.ogion.wakeword.CallPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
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

    /**
     * A chime as it reaches the phone's microphone (recordings of 2026-12-10): it rises in 10 ms,
     * falls in 15, a third harmonic at -34 dB and a tail in the room that dies out in about a
     * hundred ms.
     */
    private fun realNote(ms: Int, level: Double = 9000.0, frequency: Double = 1174.7): ShortArray {
        val length = samples(ms)
        val tail = samples(200)
        return ShortArray(length + tail) { i ->
            val envelope = if (i < length) min(1.0, min(i / samples(10).toDouble(), (length - i) / samples(15).toDouble())) else 0.0
            val room = if (i >= length) 0.03 * exp(-(i - length) / samples(40).toDouble()) else 0.0
            val phase = 2 * PI * frequency * i / SAMPLE_RATE
            (level * (envelope * (sin(phase) + 0.02 * sin(3 * phase)) + room * sin(phase)) + random.nextInt(-30, 31)).toInt().toShort()
        }
    }

    /**
     * What reaches the session: chime removed, from after the last cut (all before it is dropped).
     * In [all] all the audio without the chime, also before the cut.
     */
    private class Kept(val cut: Int, val audio: ShortArray, val all: ShortArray)

    private fun kept(echo: ChimeEcho, audio: ShortArray): Kept {
        var cut = 0
        val out = ArrayList<Short>()
        val all = ArrayList<Short>()
        for ((i, chunk) in TestAudio.chunks(audio).withIndex()) {
            val end = echo.end(chunk, chunk.size)
            val clean = echo.clean(chunk)
            if (end > 0) {
                cut = i * CHUNK_SAMPLES + end
                out.clear()
            }
            for (j in end until chunk.size) out += clean[j]
            for (j in chunk.indices) all += clean[j]
        }
        return Kept(cut, out.toShortArray(), all.toShortArray())
    }

    /**
     * What the session sends to the agent when someone replies after the chime: ChimeEcho and
     * CallSession as in the listening loop, with the echo wait up to 200 ms after the chunk of the
     * cut [kept].
     */
    private fun sent(audio: ShortArray, kept: Kept): ShortArray {
        val gate = SpeechGate().apply { TestAudio.chunks(TestAudio.noise(3000)).forEach { accept(it, it.size) } }
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate, endSilenceMs = 1000, earlyStartMs = 400, leadBeforeChime = true)
        val echo = echo()
        val busyUntil = kept.cut / CHUNK_SAMPLES + 2
        for ((i, chunk) in TestAudio.chunks(audio + TestAudio.noise(2000)).withIndex()) {
            val end = echo.end(chunk, chunk.size)
            val outcome = session.accept(echo.clean(chunk), chunk.size, feedbackBusy = i <= busyUntil, chimeEnd = end)
            if (outcome is CallSession.Outcome.Recorded) return outcome.pcm
        }
        error("the session recorded nothing")
    }

    private fun rms(audio: ShortArray, from: Int, length: Int): Double {
        var energy = 0.0
        for (i in from until minOf(from + length, audio.size)) energy += audio[i].toDouble() * audio[i]
        return sqrt(energy / length)
    }

    /** The loudest 20 ms stretch in the first [ms] of [audio]. */
    private fun loudest(audio: ShortArray, ms: Int = 300): Double =
        (0 until minOf(samples(ms), audio.size) - samples(20) step samples(5)).maxOf { rms(audio, it, samples(20)) }

    @Test
    fun `the end of the chime falling in the next chunk does not reach the agent`() {
        // On 2026-12-11: the end of a chime falling 10 ms after the boundary between two chunks got
        // through, loud, and Home Assistant turned it into "Grazie.". The test puts the chime at
        // every position in the chunk.
        val sounds = listOf(
            Triple(reopen, 90, realNote(90)),
            Triple(reopen, 180, realNote(60).copyOf(samples(120)) + realNote(60)),
        )
        for ((notes, lengthMs, sound) in sounds) {
            for (offset in 0 until CHUNK_SAMPLES step 70) {
                val audio = TestAudio.noise(200) + ShortArray(offset) + sound + TestAudio.noise(500)
                val kept = kept(echo(notes, lengthMs), audio)
                val loudest = loudest(kept.audio)
                assertTrue("$lengthMs ms sound, shifted by $offset: $loudest remains", loudest < 200)
            }
        }
    }

    @Test
    fun `the voice spoken over the end of the chime arrives whole, without the chime`() {
        // On 2026-12-11: "lascia stare" and "annulla", started while the chime was playing, arrived
        // without their start. Now the cut ends where the voice begins, and the chime is removed
        // from the voice.
        for (offset in 0 until CHUNK_SAMPLES step 70) {
            val start = samples(200) + offset
            val note = realNote(90)
            val audio = TestAudio.noise(200) + ShortArray(offset) + note + TestAudio.noise(500)
            val voiceAt = start + samples(60)
            val voice = TestAudio.voice(400, level = 1000)
            for (i in voice.indices) audio[voiceAt + i] = (audio[voiceAt + i] + voice[i]).toShort()
            val kept = kept(echo(), audio)
            val late = (kept.cut - voiceAt) * 1000 / SAMPLE_RATE
            assertTrue("shifted by $offset: the voice starts at 60 ms, the cut at ${60 + late} ms", late in -15..25)
            // Where the chime played the voice remains (volume 1000), not the chime (volume 9000).
            val sound = rms(kept.audio, 0, samples(50))
            assertTrue("shifted by $offset: volume $sound", sound in 800.0..1300.0)
            assertTrue(ChimeEcho.share(kept.audio, 0, samples(50), reopen) < 0.2)
        }
    }

    @Test
    fun `the voice right after the chime loses nothing`() {
        for (offset in 0 until CHUNK_SAMPLES step 70) {
            val noteAt = samples(200) + offset
            val audio = TestAudio.noise(200) + ShortArray(offset) + realNote(90) + TestAudio.noise(500)
            val voiceAt = noteAt + samples(110)
            val voice = TestAudio.voice(300, level = 1500)
            for (i in voice.indices) audio[voiceAt + i] = (audio[voiceAt + i] + voice[i]).toShort()
            val kept = kept(echo(), audio)
            // At most the sample where the chime fades into the voice.
            assertTrue("shifted by $offset: cut ${(kept.cut - voiceAt) * 1000 / SAMPLE_RATE} ms after the voice", kept.cut <= voiceAt + samples(5))
        }
    }

    @Test
    fun `on the real chimes from the phone only the voice remains`() {
        // The reopen chimes recorded by the phone on 2026-12-10, with "sì" or "no" after; outside git.
        val dir = File("../tools/bench-sources/chimes")
        assumeTrue(File(dir, "4c-no.wav").exists())
        // Where the chime ends and where the voice starts, in ms (measured on the volume at 5 ms).
        val clips = mapOf("4c-no" to (460 to 1030), "5b-si" to (110 to 645), "m-134924" to (190 to 435),
            "m-135001" to (230 to 250), "m-135049" to (145 to 485))
        val voice = TestAudio.readWav(File(dir, "voice-lascia-stare.wav")).copyOfRange(samples(740), samples(1740))
        val leads = ArrayList<Int>()
        for ((name, times) in clips) {
            val (noteEnd, voiceAt) = times
            val clip = TestAudio.readWav(File(dir, "$name.wav"))
            for (offset in 0 until CHUNK_SAMPLES step 130) {
                val audio = ShortArray(offset) + clip
                val kept = kept(echo(), audio)
                val cutMs = (kept.cut - offset) * 1000 / SAMPLE_RATE
                assertTrue("$name shifted by $offset: cut at $cutMs ms, the voice starts at $voiceAt", cutMs <= voiceAt)
                // In the chime tail, up to the voice, the room background remains; at most, where the chime
                // vanishes suddenly, a shadow of its end (under 300, far from the hold-back's 700).
                if (voiceAt - cutMs > 30) {
                    val before = loudest(kept.audio, ms = minOf(voiceAt - cutMs, ChimeEcho.TAIL_MS))
                    assertTrue("$name shifted by $offset: $before remains before the voice", before < 300)
                }
                // The 50 ms before the cut go back in front of a voice starting loud (CallSession):
                // with the chime removed, little of it must remain there.
                val lead = loudest(kept.all.copyOfRange(kept.cut - samples(50), kept.cut), ms = 50)
                assertTrue("$name shifted by $offset: $lead remains in the 50 ms before the cut", lead < 300)
                // And with another test's voice spoken over the end of the chime, 30 ms before it ends.
                val mixed = audio.copyOf()
                val from = offset + samples(noteEnd - 30)
                for (i in voice.indices) if (from + i < mixed.size) mixed[from + i] = (mixed[from + i] + voice[i]).toShort()
                val withVoice = kept(echo(), mixed)
                val late = (withVoice.cut - from) * 1000 / SAMPLE_RATE
                // On real chimes the cut comes on average 10-15 ms after the voice starts, at most 30.
                assertTrue("$name shifted by $offset, voice over it: cut $late ms after the voice", late <= 35)
                // What the session puts back in front of the voice, which here starts loud. Removing the
                // chime is linear: how much of it remains there shows on the chime alone, in the
                // same samples.
                val sent = sent(mixed, withVoice)
                val leadLength = (0..CallSession.LEAD_SAMPLES).first { o ->
                    (0 until 200).all { sent[o + it] == withVoice.all[withVoice.cut + it] }
                }
                if (leadLength > samples(20)) {
                    val leadNote = loudest(kept.all.copyOfRange(withVoice.cut - leadLength, withVoice.cut), ms = 50)
                    assertTrue("$name shifted by $offset, voice over it: in front of the voice the chime leaves $leadNote", leadNote < 300)
                }
                leads += leadLength
            }
        }
        assertTrue("50 ms in front of the voice only ${leads.count { it == CallSession.LEAD_SAMPLES }} times out of ${leads.size}",
            leads.count { it == CallSession.LEAD_SAMPLES } >= leads.size * 3 / 4)
    }
}

package io.github.flongo82.ogion.recording

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.listening.SpeechGate
import io.github.flongo82.ogion.listening.TestAudio
import io.github.flongo82.ogion.listening.TestAudio.plus
import io.github.flongo82.ogion.wakeword.CallPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSessionTest {
    /** A detector that already knows the room noise, as after a few seconds of listening. */
    private fun gate() = SpeechGate().apply {
        TestAudio.chunks(TestAudio.noise(3000)).forEach { accept(it, it.size) }
    }

    /** Feeds the session the audio in chunks; returns the outcome and after how many ms it came. */
    private fun run(session: CallSession, audio: ShortArray, busyMs: Int = 0): Pair<CallSession.Outcome, Int> {
        TestAudio.chunks(audio).forEachIndexed { i, chunk ->
            val outcome = session.accept(chunk, chunk.size, feedbackBusy = i * 100 < busyMs)
            if (outcome != CallSession.Outcome.Going) return outcome to (i + 1) * 100
        }
        return CallSession.Outcome.Going to audio.size * 1000 / SAMPLE_RATE
    }

    private fun ms(samples: Int) = samples * 1000 / SAMPLE_RATE

    @Test
    fun `with a pause it ignores the reply, then records from the first to the last word`() {
        val session = CallSession(Agent.SAZED, CallPath.PAUSE, gate())
        // 2 s of reply (loud, but to be ignored), 1 s of waiting, 3 s of message, then silence.
        val audio = TestAudio.voice(2000) + TestAudio.noise(1000) + TestAudio.voice(3000) + TestAudio.noise(4000)
        val (outcome, at) = run(session, audio, busyMs = 2000)
        assertTrue(outcome is CallSession.Outcome.Recorded)
        val length = ms((outcome as CallSession.Outcome.Recorded).pcm.size)
        // The message plus a little margin before and after.
        assertTrue("length $length ms", length in 3200..3800)
        assertEquals(6000 + CallSession.END_SILENCE_MS, at, 100.0)
    }

    @Test
    fun `with a pause, if nobody speaks after the reply, it gives up`() {
        val session = CallSession(Agent.SAZED, CallPath.PAUSE, gate())
        val (outcome, at) = run(session, TestAudio.voice(2000) + TestAudio.noise(8000), busyMs = 2000)
        assertSame(CallSession.Outcome.Empty, outcome)
        assertEquals(2000 + CallSession.WAIT_SPEECH_MS.toInt(), at, 100.0)
    }

    @Test
    fun `continuous, it records from right after the name`() {
        // Ogion realizes it was called 1.5 s after the name: that audio arrives all at once.
        val initial = TestAudio.voice(1500)
        val session = CallSession(Agent.SAZED, CallPath.CONTINUOUS, gate(), initial)
        val (outcome, _) = run(session, TestAudio.voice(1000) + TestAudio.noise(500) + TestAudio.voice(1000) + TestAudio.noise(3000))
        val length = ms((outcome as CallSession.Outcome.Recorded).pcm.size)
        assertTrue("length $length ms", length in 4000..4400)
    }

    @Test
    fun `continuous, if the message was already over, it closes early`() {
        val initial = TestAudio.voice(800) + TestAudio.noise(1200)
        val session = CallSession(Agent.SAZED, CallPath.CONTINUOUS, gate(), initial)
        val (outcome, at) = run(session, TestAudio.noise(3000))
        assertTrue(outcome is CallSession.Outcome.Recorded)
        assertEquals(CallSession.END_SILENCE_MS - 1200, at, 100.0)
    }

    @Test
    fun `a short burst is not a message`() {
        val session = CallSession(Agent.SAZED, CallPath.CONTINUOUS, gate(), TestAudio.voice(100))
        val (outcome, _) = run(session, TestAudio.noise(3000))
        assertSame(CallSession.Outcome.Empty, outcome)
    }

    @Test
    fun `a very long message stops at the maximum`() {
        val session = CallSession(Agent.SAZED, CallPath.CONTINUOUS, gate())
        val (outcome, at) = run(session, TestAudio.speechLike(CallSession.MAX_MS + 1000))
        assertTrue(outcome is CallSession.Outcome.Recorded)
        assertEquals(CallSession.MAX_MS, at)
    }

    @Test
    fun `the recorded voice also goes to the agent right away`() {
        val sent = mutableListOf<ShortArray>()
        val initial = TestAudio.voice(500)
        val session = CallSession(Agent.BARTIMAEUS, CallPath.CONTINUOUS, gate(), initial,
            onAudio = { samples, count -> sent += samples.copyOf(count) })
        val (outcome, _) = run(session, TestAudio.voice(1000) + TestAudio.noise(3000))
        val recorded = (outcome as CallSession.Outcome.Recorded).pcm
        val streamed = sent.fold(ShortArray(0)) { all, chunk -> all + chunk }
        // The agent gets it all, from the audio after the name to the last chunk, tail included.
        assertTrue(streamed.size >= recorded.size)
        assertTrue(streamed.copyOf(recorded.size).contentEquals(recorded))
        assertEquals(initial.size, sent.first().size)
    }

    @Test
    fun `the agent can close earlier`() {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.CONTINUOUS, gate())
        run(session, TestAudio.voice(1000))
        val outcome = session.finish()
        assertTrue(outcome is CallSession.Outcome.Recorded)
        val length = ms((outcome as CallSession.Outcome.Recorded).pcm.size)
        assertTrue("length $length ms", length in 1000..1300)
    }

    @Test
    fun `if the agent closes before anyone speaks there is no message`() {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate())
        run(session, TestAudio.noise(1000))
        assertFalse(session.heardSpeech)
        assertSame(CallSession.Outcome.Empty, session.finish())
    }

    @Test
    fun `whoever replies as soon as the agent goes quiet does not lose the first word`() {
        // The agent speaks 1.5 s, then Ogion waits for the echo until 2 s; one replies at 1.6 s.
        val audio = TestAudio.voice(1500) + TestAudio.noise(100) + TestAudio.voice(1000) + TestAudio.noise(3000)
        val early = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000, earlyStartMs = 400)
        val (kept, _) = run(early, audio, busyMs = 2000)
        // From the first word (1.6 s) to after the last (2.6 s plus the margin).
        val keptMs = ms((kept as CallSession.Outcome.Recorded).pcm.size)
        assertTrue("length $keptMs ms", keptMs in 1250..1400)
        // Without it, the recording started at 2 s: the first word was lost.
        val late = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000)
        val lostMs = ms((run(late, audio, busyMs = 2000).first as CallSession.Outcome.Recorded).pcm.size)
        assertTrue("length $lostMs ms", lostMs <= 1000)
    }

    @Test
    fun `if one starts later 300 ms before the voice are enough`() {
        // The agent speaks for 1.5 s; silence until 3 s, then half a second of voice.
        val audio = TestAudio.voice(1500) + TestAudio.noise(1500) + TestAudio.voice(500) + TestAudio.noise(3000)
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000, earlyStartMs = 400)
        val (outcome, _) = run(session, audio, busyMs = 1500)
        // 300 ms before the chunk where voice starts, the voice, 300 ms after (formerly 700 before).
        val keptMs = ms((outcome as CallSession.Outcome.Recorded).pcm.size)
        assertTrue("length $keptMs ms", keptMs in 1050..1250)
    }

    @Test
    fun `an Ogion chime does not reach the agent`() {
        // The agent speaks until 1.5 s, at 1.7 s the reopen chime plays, the echo wait ends at 2 s
        // and the reply comes right away.
        val audio = TestAudio.voice(1500) + TestAudio.noise(200) + TestAudio.voice(100, level = 8000) +
            TestAudio.noise(200) + TestAudio.voice(500) + TestAudio.noise(3000)
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000, earlyStartMs = 400)
        var outcome: CallSession.Outcome = CallSession.Outcome.Going
        for ((i, chunk) in TestAudio.chunks(audio).withIndex()) {
            // Like the listening loop: the chunk where the chime is heard is removed up to its end.
            val chimeEnd = if (i * 100 == 1700) chunk.size else 0
            outcome = session.accept(chunk, chunk.size, feedbackBusy = i * 100 < 2000, chimeEnd = chimeEnd)
            if (outcome != CallSession.Outcome.Going) break
        }
        val pcm = (outcome as CallSession.Outcome.Recorded).pcm
        // The 200 ms after the chime, the reply and the end margin remain: nothing as loud as the chime.
        assertTrue("length ${ms(pcm.size)} ms", ms(pcm.size) in 950..1050)
        assertTrue("the chime reached the agent", pcm.maxOf { kotlin.math.abs(it.toInt()) } < 8000)
    }

    @Test
    fun `a chime arriving late does not start the recording`() {
        // With the echo wait over at 1 s, at 1.2 s the mic still hears the chime (recognized as such),
        // then silence and at 2 s the reply.
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + TestAudio.voice(100, level = 8000) +
            TestAudio.noise(700) + TestAudio.voice(500) + TestAudio.noise(3000)
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000, earlyStartMs = 400)
        var outcome: CallSession.Outcome = CallSession.Outcome.Going
        for ((i, chunk) in TestAudio.chunks(audio).withIndex()) {
            val chime = i * 100 == 1200
            outcome = session.accept(chunk, chunk.size, feedbackBusy = i * 100 < 1000 || chime, chimeEnd = if (chime) chunk.size else 0)
            if (outcome != CallSession.Outcome.Going) break
        }
        val pcm = (outcome as CallSession.Outcome.Recorded).pcm
        assertTrue("the chime reached the agent", pcm.maxOf { kotlin.math.abs(it.toInt()) } < 8000)
        // 700 ms of silence from chime to reply: 300 plus the chunk stay in front of the voice.
        assertTrue("length ${ms(pcm.size)} ms", ms(pcm.size) in 1050..1250)
    }

    @Test
    fun `the voice spoken right after the chime arrives whole`() {
        // On 2026-12-10: the chime ends 60 ms into a chunk and the "sì" starts right away. Dropping
        // the whole chunk (and the next one), Home Assistant received only its end, and
        // understood "Grazie". The session receives the audio already without the chime (see
        // ChimeEcho): the room background in its place.
        val note = TestAudio.noise(60)
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + note + TestAudio.voice(340) + TestAudio.noise(3000)
        val pcm = afterChime(audio, cutMs = 1260)
        // The 340 ms of voice, all of them, led by the 50 ms before the cut, and the end margin.
        assertTrue("length ${ms(pcm.size)} ms", ms(pcm.size) in 650..750)
    }

    /** Like the listening loop: the agent speaks until 1 s, then a chime dropped up to [cutMs]; the echo wait ends with the chime's chunk. */
    private fun afterChime(audio: ShortArray, cutMs: Int, lead: Boolean = true): ShortArray {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.PAUSE, gate(), endSilenceMs = 1000, earlyStartMs = 400, leadBeforeChime = lead)
        var outcome: CallSession.Outcome = CallSession.Outcome.Going
        for ((i, chunk) in TestAudio.chunks(audio).withIndex()) {
            val chime = i * 100 == cutMs / 100 * 100
            val chimeEnd = if (chime) SAMPLE_RATE * (cutMs % 100) / 1000 else 0
            outcome = session.accept(chunk, chunk.size, feedbackBusy = i * 100 < 1000 || chime, chimeEnd = chimeEnd)
            if (outcome != CallSession.Outcome.Going) break
        }
        return (outcome as CallSession.Outcome.Recorded).pcm
    }

    private fun rms(audio: ShortArray, from: Int, length: Int): Double =
        kotlin.math.sqrt((from until from + length).sumOf { audio[it].toDouble() * audio[it] } / length)

    @Test
    fun `the s said softly over the end of the chime comes back in front of the sì`() {
        // On 2026-12-11: the "s" of the "sì" (soft, around 250) fell before the chime cut, the rest
        // started loud and Home Assistant understood "Grazie.". Before the "s", what is left of the chime.
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + TestAudio.noise(40, level = 100) +
            TestAudio.noise(50, level = 250) + TestAudio.voice(300, level = 1500) + TestAudio.noise(3000)
        val pcm = afterChime(audio, cutMs = 1290)
        val lead = rms(pcm, 0, SAMPLE_RATE * 50 / 1000)
        assertTrue("in front of the voice volume $lead, the «s» was 250", lead in 200.0..300.0)
        assertTrue("length ${ms(pcm.size)} ms", ms(pcm.size) in 640..700)
    }

    @Test
    fun `without leadBeforeChime, as for Sazed, what comes before the chime cut stays out`() {
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + TestAudio.noise(40, level = 100) +
            TestAudio.noise(50, level = 250) + TestAudio.voice(300, level = 1500) + TestAudio.noise(3000)
        val pcm = afterChime(audio, cutMs = 1290, lead = false)
        val start = rms(pcm, 0, SAMPLE_RATE * 50 / 1000)
        assertTrue("in front of the voice volume $start: the «s» came back", start > 900)
    }

    @Test
    fun `after the chime, if one starts softly, what was there before the cut stays out`() {
        // Before the cut something loud (here 3000); after the cut 40 ms of silence, then the voice.
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + TestAudio.voice(80, level = 3000) +
            TestAudio.noise(40) + TestAudio.voice(300, level = 1500) + TestAudio.noise(3000)
        val pcm = afterChime(audio, cutMs = 1280)
        // The voice peaks at 2100, what came before the cut at 4200.
        assertTrue("what came before the cut arrived", pcm.maxOf { kotlin.math.abs(it.toInt()) } < 3000)
    }

    @Test
    fun `the chime cut at the end of the chunk waits for the next chunk to decide`() {
        // The cut falls 95 ms into the chunk: 5 ms are not enough to tell if the voice starts loud.
        val audio = TestAudio.voice(1000) + TestAudio.noise(200) + TestAudio.noise(45, level = 100) +
            TestAudio.noise(50, level = 250) + TestAudio.voice(300, level = 1500) + TestAudio.noise(3000)
        val pcm = afterChime(audio, cutMs = 1295)
        val lead = rms(pcm, 0, SAMPLE_RATE * 50 / 1000)
        assertTrue("in front of the voice volume $lead, the «s» was 250", lead in 200.0..300.0)
    }

    /** A session that waits for a reply holding back faint sounds; counts what the agent receives. */
    private class Held {
        val sent = mutableListOf<Short>()
        val weak = mutableListOf<Pair<Int, Int>>()
        val session = CallSession(
            Agent.BARTIMAEUS, CallPath.PAUSE, SpeechGate().apply {
                TestAudio.chunks(TestAudio.noise(3000)).forEach { accept(it, it.size) }
            },
            waitSpeechMs = 10_000, endSilenceMs = 700, earlyStartMs = 400,
            onAudio = { samples, count -> repeat(count) { sent += samples[it] } },
            holdWeak = true, onWeak = { ms, peak -> weak += ms to peak },
        )
    }

    @Test
    fun `a faint sound with the mic reopened does not reach the agent, and it keeps waiting`() {
        // On 2026-12-10: after "Confermi?" a faint sound (140 ms, peak 326) reached Home Assistant
        // as "Grazie.". Now it is forgotten, and the "sì" that comes after gets through.
        val held = Held()
        val audio = TestAudio.voice(1000) + TestAudio.noise(500) + TestAudio.voice(140, level = 300) +
            TestAudio.noise(1500) + TestAudio.voice(200) + TestAudio.noise(2000)
        var outcome: CallSession.Outcome = CallSession.Outcome.Going
        var sentBeforeAnswer = -1
        for ((i, chunk) in TestAudio.chunks(audio).withIndex()) {
            if (i * 100 == 3100) sentBeforeAnswer = held.sent.size
            outcome = held.session.accept(chunk, chunk.size, feedbackBusy = i * 100 < 1000)
            if (outcome != CallSession.Outcome.Going) break
        }
        assertEquals("audio sent before the reply", 0, sentBeforeAnswer)
        assertEquals(1, held.weak.size)
        assertTrue("peak ${held.weak[0].second}", held.weak[0].second < CallSession.HOLD_LEVEL)
        // The reply, short, goes to the agent: it is the agent that decides ("too little voice").
        assertEquals(CallSession.Outcome.Empty, outcome)
        assertTrue(held.session.heardSpeech)
        assertTrue("sent ${ms(held.sent.size)} ms", ms(held.sent.size) in 1000..1500)
        assertTrue("the reply did not arrive", held.sent.maxOf { kotlin.math.abs(it.toInt()) } > 2000)
    }

    @Test
    fun `a dull thud after «Dimmi» does not reach the agent`() {
        // On 2026-12-11: after "Dimmi.", in the silence, a dull thud (80 ms, peak 480) passed the
        // threshold of the time (400) and became "Grazie.".
        val held = Held()
        val audio = TestAudio.voice(1000) + TestAudio.noise(600) + TestAudio.voice(80, level = 480) + TestAudio.noise(10_000)
        val (outcome, _) = run(held.session, audio, busyMs = 1000)
        assertEquals(CallSession.Outcome.Empty, outcome)
        assertEquals(0, held.sent.size)
        assertEquals(1, held.weak.size)
        assertTrue(!held.session.heardSpeech)
    }

    @Test
    fun `a loud reply goes to the agent right away, with the audio before it`() {
        val held = Held()
        val audio = TestAudio.voice(1000) + TestAudio.noise(500) + TestAudio.voice(160) + TestAudio.noise(1500)
        val chunks = TestAudio.chunks(audio)
        // Up to and including the first chunk with voice.
        for ((i, chunk) in chunks.withIndex().take(16)) held.session.accept(chunk, chunk.size, feedbackBusy = i * 100 < 1000)
        assertTrue("sent ${ms(held.sent.size)} ms", ms(held.sent.size) >= 300)
    }

    @Test
    fun `a reply said softly but long goes to the agent whole`() {
        val held = Held()
        val audio = TestAudio.voice(1000) + TestAudio.noise(500) + TestAudio.voice(400, level = 300) + TestAudio.noise(1500)
        val (outcome, _) = run(held.session, audio, busyMs = 1000)
        assertTrue(held.weak.isEmpty())
        val pcm = (outcome as CallSession.Outcome.Recorded).pcm
        // The agent received everything, from the start: the held-back chunks too.
        assertTrue("sent ${ms(held.sent.size)} ms, recorded ${ms(pcm.size)}", held.sent.size >= pcm.size)
    }

    @Test
    fun `knows how much voice it heard and keeps all the recorded audio`() {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.CONTINUOUS, gate(), TestAudio.voice(500), endSilenceMs = 1000)
        run(session, TestAudio.noise(300))
        assertEquals(500.0, session.speechMs.toDouble(), 20.0)
        assertEquals(SAMPLE_RATE * 800 / 1000, session.recorded().size)
    }

    @Test
    fun `for a live agent one second of silence is enough`() {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.CONTINUOUS, gate(), endSilenceMs = 1_000)
        // A "sì": half a second of voice, then silence.
        val (outcome, at) = run(session, TestAudio.voice(500) + TestAudio.noise(3000))
        assertTrue(outcome is CallSession.Outcome.Recorded)
        assertEquals(500 + 1_000, at, 100.0)
    }

    @Test
    fun `knows how long ago the phrase ended`() {
        val session = CallSession(Agent.BARTIMAEUS, CallPath.CONTINUOUS, gate())
        run(session, TestAudio.voice(1000) + TestAudio.noise(700))
        assertTrue(session.heardSpeech)
        assertEquals(700, session.trailingSilenceMs, 40.0)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Double) =
        assertTrue("expected $expected ms, got $actual ms", kotlin.math.abs(expected - actual) <= tolerance)
}

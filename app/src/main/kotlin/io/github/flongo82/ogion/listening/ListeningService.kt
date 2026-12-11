package io.github.flongo82.ogion.listening

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.agents.Chime
import io.github.flongo82.ogion.agents.Reactions
import io.github.flongo82.ogion.agents.Voice
import io.github.flongo82.ogion.link.AgentLink
import io.github.flongo82.ogion.link.AudioStream
import io.github.flongo82.ogion.link.Conversations
import io.github.flongo82.ogion.link.Expects
import io.github.flongo82.ogion.link.Input
import io.github.flongo82.ogion.link.Kind
import io.github.flongo82.ogion.link.LinkFailure
import io.github.flongo82.ogion.link.Links
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.recording.CallSession
import io.github.flongo82.ogion.recording.VoiceNotes
import io.github.flongo82.ogion.telegram.Telegram
import io.github.flongo82.ogion.wakeword.CallPath
import io.github.flongo82.ogion.wakeword.Detection
import io.github.flongo82.ogion.wakeword.NameCheck
import io.github.flongo82.ogion.wakeword.NameEnd
import io.github.flongo82.ogion.wakeword.VoskDetector
import io.github.flongo82.ogion.wakeword.VoskModelInstaller
import io.github.flongo82.ogion.wakeword.WakeWords
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The foreground service that listens: it keeps the microphone open, passes the audio to Vosk
 * when someone is speaking (see [Doze]) and, when it hears a name, calls the agent. For Sazed
 * it records the message and makes a voice note of it; to agents with an [AgentLink], like
 * Bartimaeus, it sends the voice while you speak and speaks their reply. Android shows its
 * notification while it is active.
 */
/** An agent awaiting a reply, and what kind: the listening loop reopens the microphone for it. */
private class FollowUp(val agent: Agent, val expects: Expects?)

class ListeningService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var voice: Voice? = null
    private val chime = Chime()
    private val main = Handler(Looper.getMainLooper())
    /** Voice notes are encoded and saved here, without stopping listening. */
    private val saver = Executors.newSingleThreadExecutor()
    private val debuggable by lazy { applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }
    /** Development build only: the test diary in files/diary.txt. */
    private val diary by lazy { if (debuggable) Diary(filesDir) else null }
    /** Development build only: the audio around every call, for the lab. */
    private val clips by lazy { if (debuggable) CallClips(filesDir) else null }
    /** The exchanges with the agents run here, outside the listening loop. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val conversations = Conversations()
    /** The last exchange with an agent: while it is in progress, Ogion looks for no other calls. */
    @Volatile private var exchange: Job? = null
    /** The agent waiting for a reply: the listening loop reopens the microphone for it. */
    private val followUp = AtomicReference<FollowUp?>(null)
    /** When the last phrase for an agent ended (elapsedRealtime), to measure reply times. */
    private val phraseEnd = AtomicLong(0)
    /** When the last reply, or the last error, of an agent arrived (elapsedRealtime). */
    private val answeredAt = AtomicLong(0)

    /** Writes to the Android log and, in the development build, to the diary. */
    private fun note(message: String, debug: Boolean = false) {
        if (debug) Log.d(TAG, message) else Log.i(TAG, message)
        diary?.write(message)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, Notifications.LISTENING_ID, Notifications.listening(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: SecurityException) {
            return refuseFromBackground(e)
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            return refuseFromBackground(e)
        }
        // Development build only: a file in files/test-audio to listen to instead of the
        // microphone, or "microphone" to go back to it. It starts over from the beginning.
        val test = intent?.getStringExtra(EXTRA_TEST_AUDIO)
            ?.takeIf { applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }
        if (test != null && running) stopWorker()
        if (!running) {
            val file = test?.takeIf { it != TEST_MICROPHONE }?.let { File(File(filesDir, "test-audio"), File(it).name) }
            startListening(file?.takeIf { it.isFile })
        }
        intent?.getStringExtra(EXTRA_TEST_TEXT)?.takeIf { debuggable && it.isNotBlank() }?.let(::testText)
        return START_STICKY
    }

    /** Android does not let the microphone open from the background: we ask to tap the notification. */
    private fun refuseFromBackground(e: Exception): Int {
        Log.w(TAG, "Listening start refused", e)
        diary?.write("Listening start refused: $e")
        Notifications.showResume(this)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun startListening(testAudio: File?) {
        running = true
        OgionState.setStatus(OgionState.Status.PREPARING)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ogion:listening")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (voice == null) voice = Voice(this)
        worker = thread(name = "ogion-listening") { listen(testAudio) }
    }

    private fun listen(testAudio: File?) {
        try {
            VoiceNotes.load(this)
            Telegram.start(this)
            val modelDir = VoskModelInstaller.install(this)
            VoskDetector(modelDir, WakeWords.loadDecoys(assets)).use { detector ->
                note("Second check ready in ${detector.warmUp()} ms", debug = true)
                val source = if (testAudio != null) WavSource(testAudio) else Microphone(::onSilenced)
                source.use { loop(it, detector) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Listening interrupted", e)
            diary?.write("Listening interrupted: $e")
            OgionState.setError(e.message ?: e.javaClass.simpleName)
            Notifications.showError(this, e.message ?: e.javaClass.simpleName)
            main.post { stopListening() }
        } finally {
            // Without listening nobody sends voice to the agent any more or reopens the microphone.
            exchange?.cancel()
            followUp.set(null)
        }
    }

    private fun loop(source: AudioSource, detector: VoskDetector) {
        source.start()
        OgionState.setStatus(OgionState.Status.LISTENING)
        note("Listening started (${if (source is Microphone) "microphone" else "test file"})")
        val buffer = ShortArray(CHUNK_SAMPLES)
        val ring = AudioRing(RING_SECONDS * SAMPLE_RATE)
        val gate = SpeechGate()
        val doze = Doze()
        var session: CallSession? = null
        /** The voice that goes to the agent during the session, if the agent listens while you speak. */
        var stream: AudioStream? = null
        /**
         * Pause call to an agent that listens while you speak: where the message would start if
         * you were already speaking, until the agent's reply is heard; -1 if not.
         */
        var bargeFrom = -1L
        /** Mic reopened for a reply: the sound that says so, to play as soon as the agent has finished speaking. */
        var reopenCue: FollowUp? = null
        /** Recognizes Ogion's last sound in the microphone, and which one it was. */
        val chimeEcho = ChimeEcho()
        var chimeSeen: Chime.Played? = null
        var lastCall = 0L
        val probe = if (debuggable) Probe(::note, getSystemService(PowerManager::class.java)) else null
        var readEnd = 0L
        while (running) {
            val readStart = System.nanoTime()
            if (readEnd > 0) probe?.worked(readStart - readEnd)
            val count = source.read(buffer)
            readEnd = System.nanoTime()
            if (count < 0) error("Microphone read failed ($count)")
            ring.write(buffer, count)
            // While an agent replies, or Ogion plays a sound, the microphone hears them too; chimes even late.
            val played = chime.lastPlayed
            if (played != null && played !== chimeSeen) {
                chimeSeen = played
                chimeEcho.expect(played.notes, played.lengthMs, played.delayMs)
            }
            val chimeEnd = chimeEcho.end(buffer, count)
            val busy = voice?.isBusy == true || chime.isBusy || chimeEnd > 0
            probe?.accept(buffer, count, detector, gate, session != null, session == null && !busy && doze.awake)

            val current = session
            if (current != null) {
                detector.skip(count)
                val live = stream
                if (live != null && bargeFrom >= 0) {
                    if (voice?.isPending != true) {
                        bargeFrom = -1
                    } else if (NameEnd.stillSpeaking(gate.classify(ring.since(bargeFrom)))) {
                        // Already speaking after a comma: no reply, the voice goes to the agent from the end of the name.
                        voice?.stop()
                        session = liveSession(current.agent, CallPath.CONTINUOUS, gate, live, messageAudio(ring, bargeFrom))
                        note("Continuous after a short pause: ${current.agent} does not reply aloud, already speaking " +
                            "(voice from the end of the name, ${(ring.position - bargeFrom) * 1000 / SAMPLE_RATE} ms ago)")
                        bargeFrom = -1
                        continue
                    }
                }
                reopenCue?.let { cue ->
                    if (voice?.isSpeaking != true) {
                        chime.reopened(cue.agent, cue.expects)
                        reopenCue = null
                    }
                }
                // Ogion's chimes do not go to the agent, not even as audio before the phrase: what
                // comes up to their end is thrown away, and they are removed from the voice said
                // over them.
                var outcome = current.accept(chimeEcho.clean(buffer), count, busy, chimeEnd)
                if (live != null && current.heardSpeech) {
                    phraseEnd.set(SystemClock.elapsedRealtime() - current.trailingSilenceMs)
                }
                // The agent noticed before Ogion that the phrase ended, or stopped listening.
                if (outcome == CallSession.Outcome.Going && live?.stoppedByAgent == true) outcome = current.finish()
                when (outcome) {
                    CallSession.Outcome.Going -> continue
                    is CallSession.Outcome.Recorded -> {
                        // The reply can arrive within a few milliseconds: first the output wakes up, then the sound.
                        // If the exchange failed, no sound: the error one comes from the exchange.
                        // If the reply is already heard, none either: the sound would end up over it.
                        val answered = replyStarted(live)
                        if (live == null) {
                            Reactions.onRecorded(this, current.agent, voice, chime)
                        } else if (!live.failed && !answered) {
                            voice?.prepare()
                            recordedIfLate(current.agent)
                        }
                        if (live != null) {
                            live.close()
                            note("Voice for ${current.agent}: ${outcome.pcm.size * 1000L / SAMPLE_RATE} ms, " +
                                "speech ${current.speechMs} ms" + endedBy(live) +
                                (if (answered) ", reply already started: no sound" else "") + sentClip(current))
                        } else {
                            save(current.agent, outcome.pcm, gate)
                        }
                    }
                    CallSession.Outcome.Empty -> when {
                        live == null -> {
                            note("No message for ${current.agent} (background noise ${gate.floor.toInt()})")
                            Reactions.onNothing(this, current.agent, voice, chime)
                        }
                        // Little voice, but a "sì" is short: the agent decides, it has already received it.
                        current.heardSpeech -> {
                            val quiet = live.failed || replyStarted(live)
                            if (!quiet) voice?.prepare()
                            live.close()
                            note("Little voice for ${current.agent} (speech ${current.speechMs} ms): the agent decides" +
                                endedBy(live) + sentClip(current))
                            if (!quiet) recordedIfLate(current.agent)
                        }
                        // The agent stopped listening before anyone spoke: its error comes from the exchange.
                        live.stoppedByAgent -> note("${current.agent} stopped listening before anyone spoke")
                        else -> {
                            live.close()
                            exchange?.cancel()
                            note("No reply for ${current.agent} (background noise ${gate.floor.toInt()})")
                            Reactions.onNothing(this, current.agent, voice, chime)
                        }
                    }
                }
                session = null
                stream = null
                bargeFrom = -1
                reopenCue = null
                OgionState.setRecordingFor(null)
                continue
            }
            // The agent is waiting for a reply: mic reopened, without a wake word.
            val waiting = followUp.getAndSet(null)
            val waitingLink = waiting?.agent?.let(Links::forAgent)
            if (waiting != null && waitingLink != null) {
                val live = AudioStream(::prepareVoice)
                stream = live
                phraseEnd.set(0)
                // A yes or a no is short: the phrase closes after less silence.
                val endSilenceMs = if (waiting.expects == Expects.YES_NO) YES_NO_END_SILENCE_MS else LIVE_END_SILENCE_MS
                session = liveSession(waiting.agent, CallPath.PAUSE, gate, live,
                    waitSpeechMs = FOLLOW_UP_WAIT_MS, endSilenceMs = endSilenceMs)
                reopenCue = waiting
                startExchange(waiting.agent, waitingLink, Input.Audio(live))
                OgionState.setRecordingFor(waiting.agent)
                note("Mic reopened for ${waiting.agent}" + when (waiting.expects) {
                    Expects.YES_NO -> ", expects yes or no (end of phrase $endSilenceMs ms)"
                    Expects.ANSWER -> ", expects a reply"
                    else -> ""
                })
                detector.skip(count)
                continue
            }
            if (busy || exchange?.isActive == true) {
                detector.skip(count)
                continue
            }

            val voiced = gate.accept(buffer, count).any { it }
            val detection = when (val step = doze.next(voiced, count)) {
                Doze.Step.Listen -> detector.accept(buffer, count)
                is Doze.Step.Wake -> {
                    // The last chunk is already in the audio buffer: Vosk receives the replay plus the chunk.
                    val back = detector.rewind(step.preRoll)
                    val audio = ring.since(ring.position - count - back)
                    detector.accept(audio, audio.size)
                }
                Doze.Step.Sleep -> detector.flush().also { detector.skip(count) }
                Doze.Step.Skip -> {
                    detector.skip(count)
                    null
                }
            }
            OgionState.setHeard(detector.lastHeard)
            val now = SystemClock.elapsedRealtime()
            if (detection == null || now - lastCall <= COOLDOWN_MS) continue
            val sinceName = (ring.position - detection.nameEndSample) * 1000 / SAMPLE_RATE
            val sound = soundAround(detection, ring, gate)
            val loud = sound.voiceFraction >= NameCheck.MIN_VOICE_FRACTION
            val check = if (loud && NameCheck.needsTranscript(detection.agent)) {
                transcribe(detector, detection, ring)
            } else {
                null
            }
            val verdict = NameCheck.verdict(detection.agent, detection.path, sound, check?.transcript)
            val accepted = verdict == NameCheck.Verdict.Accepted
            val clip = clips?.let { saveClip(it, detection, ring, accepted) }
            val details = "${detection.agent}, ${detection.path}, «${detection.heard}», name ended $sinceName ms ago, " +
                "voice ${(sound.voiceFraction * 100).toInt()}%, silence before ${"%.2f".format(sound.silenceBefore)} s" +
                (check?.let { ", the full model hears «${it.transcript}» (${it.millis} ms)" } ?: "") +
                (clip?.let { ", audio in calls/${it.name}" } ?: "")
            if (!accepted) {
                val why = if (verdict == NameCheck.Verdict.TooWeak) "too weak" else "not confirmed"
                note("Rejected ($why): $details")
                continue
            }
            lastCall = now
            val link = if (detection.agent.connected) Links.forAgent(detection.agent)?.takeIf { Kind.AUDIO in it.accepts } else null
            // Only the message goes to the agent that listens while you speak: no name tail.
            val messageStart = if (link != null) messageStart(detection, ring, gate) else detection.nameEndSample - NAME_MARGIN_SAMPLES
            val afterName = if (link != null) gate.classify(ring.since(messageStart)) else BooleanArray(0)
            val voiceAfterName = afterName.count { it } * SpeechGate.FRAME_MS
            // Vosk sometimes closes the phrase on the name even if you keep speaking: then it is continuous.
            val call = if (link != null && detection.path == CallPath.PAUSE && NameEnd.stillSpeaking(afterName)) {
                detection.copy(path = CallPath.CONTINUOUS)
            } else {
                detection
            }
            // A little voice after the name, but not enough to tell: "Dimmi." (tell me) waits, and if you are
            // already speaking Ogion is in time to silence it (see bargeFrom).
            val patient = call.path == CallPath.PAUSE && voiceAfterName > 0
            note("Call: $details" +
                (if (link != null) ", message from ${(messageStart - detection.nameEndSample) * 1000 / SAMPLE_RATE} ms " +
                    "from the end of the name, voice after the name $voiceAfterName ms" else "") +
                (if (call.path != detection.path) ", already speaking: continuous" else "") +
                if (patient) ", spoken reply on hold" else "")
            Reactions.onCalled(this, call, voice, chime, patient, live = link != null)
            if (call.agent.connected) {
                val initial = when {
                    call.path != CallPath.CONTINUOUS -> ShortArray(0)
                    link != null -> messageAudio(ring, messageStart)
                    else -> ring.since(messageStart)
                }
                if (link != null) {
                    // The voice goes to the agent while you speak: the pipeline starts at once, to lose no time later.
                    val live = AudioStream(::prepareVoice)
                    stream = live
                    phraseEnd.set(0)
                    session = liveSession(call.agent, call.path, gate, live, initial)
                    // Until the reply is heard, it can still turn out that you were already speaking.
                    bargeFrom = if (call.path == CallPath.PAUSE) messageStart else -1
                    startExchange(call.agent, link, Input.Audio(live))
                } else {
                    session = CallSession(call.agent, call.path, gate, initial)
                }
                OgionState.setRecordingFor(call.agent)
            }
        }
    }

    /**
     * Sends [input] to the agent, outside the listening loop, within the ongoing conversation, and
     * speaks its reply. If the agent is waiting for a reply and you were speaking ([reopen]), the
     * listening loop reopens the microphone.
     */
    private fun startExchange(agent: Agent, link: AgentLink, input: Input, reopen: Boolean = input is Input.Audio) {
        // The reply arrives between half a second and a few seconds: meanwhile the voice warms up.
        voice?.warmEngine(agent)
        exchange = scope.launch {
            val started = SystemClock.elapsedRealtime()
            val conversation = conversations.get(agent)
            try {
                val reply = link.send(input, conversation)
                val replyAt = SystemClock.elapsedRealtime()
                answeredAt.set(replyAt)
                conversations.update(agent, reply.conversation)
                val millis = replyAt - started
                if (debuggable) {
                    note("Reply from $agent in $millis ms: «${reply.text.orEmpty()}»" +
                        (reply.heard?.let { ", understood «$it»" } ?: "") +
                        ", conversation ${reply.conversation?.id ?: "none"}" +
                        (if (conversation != null) " (continuing ${conversation.id})" else "") +
                        (reply.outcome?.let { ", outcome $it" } ?: "") +
                        when {
                            !reply.expectsReply -> ""
                            reply.expects == Expects.YES_NO -> ", expects yes or no"
                            else -> ", expects a reply"
                        })
                } else {
                    Log.i(TAG, "Reply from $agent in $millis ms")
                }
                OgionState.setExchange(OgionState.Exchange(agent, (input as? Input.Text)?.text ?: reply.heard,
                    reply.text, reply.conversation?.id, reply.expectsReply, null))
                // First the voice, then the microphone: the session waits for the reply to finish.
                val handedAt = SystemClock.elapsedRealtime()
                val spoke = Reactions.onReply(this@ListeningService, agent, reply, voice, chime)
                if (reply.expectsReply && reopen) followUp.set(FollowUp(agent, reply.expects))
                val end = phraseEnd.get()
                if (debuggable && input is Input.Audio && end > 0) {
                    val spokenAt = if (spoke) voiceStart(after = handedAt) else null
                    note("Timings of $agent from the end of the phrase: reply in ${replyAt - end} ms" +
                        (spokenAt?.let { ", voice in ${it - end} ms" } ?: if (spoke) "" else ", no voice"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                answeredAt.set(SystemClock.elapsedRealtime())
                val failure = e as? LinkFailure ?: LinkFailure(LinkFailure.Reason.AGENT, e.toString(), e)
                Log.w(TAG, "Exchange with $agent failed (${failure.reason})", e)
                diary?.write("Exchange with $agent failed (${failure.reason}): ${failure.message}")
                OgionState.setExchange(OgionState.Exchange(agent, (input as? Input.Text)?.text, null,
                    conversation?.id, false, "${failure.reason}: ${failure.message}"))
                Reactions.onFailure(this@ListeningService, agent, failure.reason, voice, chime)
            }
        }
    }

    /** When the text-to-speech started the phrase given after [after], or null if not within 3 seconds. */
    private suspend fun voiceStart(after: Long): Long? {
        repeat(150) {
            val started = voice?.startedAt ?: return null
            if (started >= after) return started
            delay(20)
        }
        return null
    }

    /** Development build only: sends a written phrase to Bartimaeus, as if I had said it. */
    private fun testText(text: String) {
        val agent = Agent.BARTIMAEUS
        val link = Links.forAgent(agent)
        if (link == null || Kind.TEXT !in link.accepts) {
            note("Text test: $agent is not connected (secrets/home-assistant.properties missing)")
            return
        }
        note("Text test for $agent: «$text»")
        startExchange(agent, link, Input.Text(text), reopen = false)
    }

    private fun onSilenced(silenced: Boolean) {
        note(if (silenced) "Android muted the microphone" else "The microphone is open again")
        OgionState.setSilenced(silenced)
    }

    /**
     * Development build only: every 5 seconds of audio it writes how loud the incoming audio is,
     * what Vosk understood, whether the screen is on and whether listening keeps up:
     * "work" is the time spent analyzing the audio, as a percentage; if the window lasts more
     * than 5 seconds the analysis is slower than the audio, and Android throws away some chunks.
     * The words are only those of the grammar (names and decoys): no transcription.
     * "Vosk awake" is the part of the window in which Vosk was listening (see [Doze]).
     */
    private class Probe(private val note: (String, Boolean) -> Unit, private val power: PowerManager) {
        private var chunks = 0
        private var peak = 0
        private var sumSquares = 0.0
        private var samples = 0L
        private var finals = 0
        private var listened = 0
        private var workNanos = 0L
        private var windowStart = System.nanoTime()

        fun worked(nanos: Long) {
            workNanos += nanos
        }

        fun accept(buffer: ShortArray, count: Int, detector: VoskDetector, gate: SpeechGate, inSession: Boolean, awake: Boolean) {
            for (i in 0 until count) {
                val v = buffer[i].toInt()
                peak = maxOf(peak, kotlin.math.abs(v))
                sumSquares += v.toDouble() * v
            }
            samples += count
            if (awake) listened++
            if (++chunks < PROBE_CHUNKS) return
            val rms = kotlin.math.sqrt(sumSquares / samples).toInt()
            val now = System.nanoTime()
            val window = (now - windowStart) / 1e9
            note(
                "Probe: screen ${if (power.isInteractive) "on" else "off"}, mean level $rms, peak $peak, " +
                    "floor ${gate.floor.toInt()}, work ${workNanos * 100 / (now - windowStart)}%, " +
                    "window ${"%.1f".format(window)} s, phrases closed ${detector.finals - finals}, " +
                    "last «${detector.lastFinal}», session $inSession, Vosk awake ${listened * 100 / chunks}%",
                true,
            )
            windowStart = now
            workNanos = 0
            finals = detector.finals
            listened = 0
            chunks = 0
            peak = 0
            sumSquares = 0.0
            samples = 0
        }
    }

    /** What the full model heard, without grammar, and in how long. */
    private class Check(val transcript: String, val millis: Long)

    /** For each 20 ms frame around the name, if it is voice: how loud the name is and if silence came before. */
    private fun soundAround(detection: Detection, ring: AudioRing, gate: SpeechGate): NameCheck.Sound {
        val from = maxOf(ring.oldest, detection.nameStartSample - SOUND_BEFORE_SAMPLES)
        val voice = gate.classify(ring.slice(from, detection.nameEndSample))
        val frame = SpeechGate.FRAME_SAMPLES
        return NameCheck.Sound(
            voice,
            ((detection.nameStartSample - from) / frame).toInt(),
            ((detection.nameEndSample - from) / frame).toInt(),
        )
    }

    /**
     * A session for an agent that listens while you speak: every chunk goes straight to [live], the
     * phrase closes after a short silence and, if you start speaking as soon as the agent falls
     * silent, the first word is not lost while waiting for the echo.
     */
    private fun liveSession(
        agent: Agent, path: CallPath, gate: SpeechGate, live: AudioStream,
        initial: ShortArray = ShortArray(0), waitSpeechMs: Long = CallSession.WAIT_SPEECH_MS,
        endSilenceMs: Int = LIVE_END_SILENCE_MS,
    ) = CallSession(
        agent, path, gate, initial,
        waitSpeechMs = waitSpeechMs, maxMs = LIVE_MAX_MS, onAudio = live::write,
        endSilenceMs = endSilenceMs, earlyStartMs = LIVE_EARLY_START_MS,
        // A reply is waited for in silence: a weak sound must not reach the agent.
        holdWeak = path == CallPath.PAUSE,
        onWeak = { speechMs, peak ->
            note("Sound too weak for $agent ignored (voice $speechMs ms, peak $peak): still waiting")
        },
        // A reply that started over the end of the chime does not lose its soft onset.
        leadBeforeChime = true,
    )

    /** Development build only: saves the audio sent to the agent and says where, for the diary. */
    private fun sentClip(session: CallSession): String {
        val clips = clips ?: return ""
        val pcm = session.recorded()
        if (pcm.isEmpty()) return ""
        val file = clips.fileForAgent(session.agent)
        saver.execute {
            runCatching { clips.save(file, pcm) }.onFailure { Log.w(TAG, "Audio sent to the agent not saved", it) }
        }
        return ", sent audio in calls/${file.name}"
    }

    /** The agent heard the end of the phrase: the audio output wakes up for its reply. */
    private fun prepareVoice() {
        voice?.prepare()
    }

    /**
     * The audio of the message for an agent that listens while you speak, from [from], preceded by a
     * little digital silence: if the audio starts abruptly on the voice, Whisper loses the first
     * syllable ("annulla" became "nulla"). Zeros and not the audio from before, which is the name
     * tail. The onset rises over [LIVE_FADE_IN_SAMPLES]: a sharp step from the zeros to the voice
     * sounds like a consonant (with zeros alone, "annulla" became "da nulla").
     */
    private fun messageAudio(ring: AudioRing, from: Long): ShortArray {
        val message = ring.since(from)
        val fade = minOf(LIVE_FADE_IN_SAMPLES, message.size)
        for (i in 0 until fade) message[i] = (message[i] * i / fade).toShort()
        return ShortArray(LIVE_LEAD_ZEROS_SAMPLES) + message
    }

    /** The listening sample where the message starts, after the final "s" of the name and its tail (see [NameEnd]). */
    private fun messageStart(detection: Detection, ring: AudioRing, gate: SpeechGate): Long {
        val from = maxOf(ring.oldest, detection.nameEndSample - NameEnd.EARLY_SEARCH_BEFORE_SAMPLES)
        val audio = ring.since(from)
        val start = from + NameEnd.messageStart(audio, (detection.nameEndSample - from).toInt(), gate.floor)
        return minOf(start + NameEnd.AFTER_HISS_SAMPLES, ring.position)
    }

    /** Has the full model listen again to the audio around the name (see [WakeWords.confirmed]). */
    private fun transcribe(detector: VoskDetector, detection: Detection, ring: AudioRing): Check {
        val maxName = (NameCheck.NAME_MAX_S * SAMPLE_RATE).toLong()
        val start = maxOf(detection.nameStartSample, detection.nameEndSample - maxName) -
            (WakeWords.CONFIRM_BEFORE_S * SAMPLE_RATE).toLong()
        val end = detection.nameEndSample + (WakeWords.CONFIRM_AFTER_S * SAMPLE_RATE).toLong()
        val started = SystemClock.elapsedRealtime()
        val transcript = detector.transcribe(ring.slice(start, end))
        return Check(transcript, SystemClock.elapsedRealtime() - started)
    }

    /**
     * The "recorded" sound for an agent that listens while you speak: only if after
     * [RECORDED_IF_LATE_MS] the reply has not arrived yet, that is when the agent is working.
     * Usually the reply arrives earlier, and the sound would just be one more chime (Francesco's
     * choice, 2026-12-10).
     */
    private fun recordedIfLate(agent: Agent) {
        val since = SystemClock.elapsedRealtime()
        scope.launch {
            delay(RECORDED_IF_LATE_MS)
            if (answeredAt.get() < since && running) {
                note("$agent has not replied yet after $RECORDED_IF_LATE_MS ms: recorded sound")
                Reactions.onRecorded(this@ListeningService, agent, voice, chime)
            }
        }
    }

    /**
     * True if the agent's reply is already heard when Ogion closes the phrase: it happens when
     * the agent hears the end before Ogion and replies right away (on 2026-12-10, "È già tutto
     * com'era prima." started 20 ms after the "recorded" sound).
     */
    private fun replyStarted(live: AudioStream?): Boolean = live != null && voice?.isSpeaking == true

    /** For the diary: who closed the audio sent to the agent, if it was not Ogion. */
    private fun endedBy(live: AudioStream): String = when {
        live.failed -> ", exchange failed"
        live.stoppedByAgent -> ", end of the phrase heard by the agent"
        else -> ""
    }

    /** Saves, without stopping listening, the audio from a few seconds before the name ended to now. */
    private fun saveClip(clips: CallClips, detection: Detection, ring: AudioRing, accepted: Boolean): File {
        val file = clips.fileFor(detection, accepted)
        val pcm = ring.since(detection.nameEndSample - CallClips.BEFORE_NAME_SAMPLES)
        saver.execute {
            runCatching { clips.save(file, pcm) }.onFailure { Log.w(TAG, "Call audio not saved", it) }
        }
        return file
    }

    private fun save(agent: Agent, pcm: ShortArray, gate: SpeechGate) {
        note("Voice note for $agent: ${pcm.size * 1000L / SAMPLE_RATE} ms (background noise ${gate.floor.toInt()})")
        val context = applicationContext
        saver.execute {
            try {
                VoiceNotes.save(context, agent, pcm)
            } catch (e: Exception) {
                Log.e(TAG, "Voice note not saved", e)
                Notifications.showError(context, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun stopWorker() {
        running = false
        worker?.join(JOIN_TIMEOUT_MS)
        worker = null
    }

    private fun stopListening() {
        diary?.write("Listening stopped")
        stopWorker()
        closeVoice()
        releaseWakeLock()
        OgionState.setStatus(OgionState.Status.STOPPED)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeVoice() {
        voice?.close()
        voice = null
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        closeVoice()
        chime.close()
        saver.shutdown()
        releaseWakeLock()
        OgionState.setStatus(OgionState.Status.STOPPED)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.flongo82.ogion.STOP"
        const val EXTRA_TEST_AUDIO = "test_audio"
        /** Development build only: a written phrase for Bartimaeus (see dev/test-ha.sh). */
        const val EXTRA_TEST_TEXT = "test_text"
        private const val TEST_MICROPHONE = "microphone"
        private const val TAG = "Ogion"
        private const val COOLDOWN_MS = 1_500L
        private const val JOIN_TIMEOUT_MS = 2_000L
        /** How much audio to keep in memory to start the voice note right after the name. */
        private const val RING_SECONDS = 10
        private const val PROBE_CHUNKS = 50
        /**
         * When continuous, the voice note starts a moment before the end of the name according to
         * Vosk: better a fragment of "zed" than the start of the first word cut off. For an agent
         * that listens while you speak, instead, the message starts after the real end of the name
         * (see [NameEnd]).
         */
        private const val NAME_MARGIN_SAMPLES = SAMPLE_RATE * 80 / 1000
        /** How much audio before the name to look at for silence: more than what [NameCheck] needs. */
        private const val SOUND_BEFORE_SAMPLES = SAMPLE_RATE * 3L
        /** How long you can speak to an agent that listens while you speak. */
        private const val LIVE_MAX_MS = 30_000
        /**
         * The silence that closes a phrase for an agent that listens while you speak: shorter than
         * the one for voice notes, so that short replies ("sì", "no") arrive sooner. Usually the
         * end is already heard by the agent (Home Assistant after less than a second); this applies
         * when it fails to.
         */
        private const val LIVE_END_SILENCE_MS = 1_000
        /**
         * The same when the agent expects a yes or a no: on 2026-12-09 after a "no" Home Assistant
         * did not hear the end, and Ogion waited the whole second.
         */
        private const val YES_NO_END_SILENCE_MS = 700
        /** After how long, if the agent has not replied yet, to play "recorded". */
        private const val RECORDED_IF_LATE_MS = 1_000L
        /**
         * How much audio to keep from the last moments in which the agent counts as busy: after its
         * voice Ogion ignores the microphone because of the echo (400 ms), and whoever replied
         * right away lost the first word ("che ore sono?" (what time is it?) arrived as "sono").
         */
        private const val LIVE_EARLY_START_MS = 400
        /** The digital silence before the message said right after the name (see [messageAudio]). */
        private const val LIVE_LEAD_ZEROS_SAMPLES = SAMPLE_RATE * 250 / 1000
        private const val LIVE_FADE_IN_SAMPLES = SAMPLE_RATE * 20 / 1000
        /** After a question from the agent, how long to wait for a reply to begin. */
        private const val FOLLOW_UP_WAIT_MS = 10_000L
    }
}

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
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.recording.CallSession
import io.github.flongo82.ogion.recording.VoiceNotes
import io.github.flongo82.ogion.telegram.Telegram
import io.github.flongo82.ogion.wakeword.CallPath
import io.github.flongo82.ogion.wakeword.Detection
import io.github.flongo82.ogion.wakeword.NameCheck
import io.github.flongo82.ogion.wakeword.VoskDetector
import io.github.flongo82.ogion.wakeword.VoskModelInstaller
import io.github.flongo82.ogion.wakeword.WakeWords
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The foreground service that listens: it keeps the microphone open, passes the audio to Vosk
 * when someone is speaking (see [Doze]) and, when it hears a name, calls the agent and records the
 * message. Android shows its notification while it is active.
 */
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
            // While an agent replies, or Ogion plays a sound, the microphone hears them too.
            val busy = voice?.isBusy == true || chime.isBusy
            probe?.accept(buffer, count, detector, gate, session != null, session == null && !busy && doze.awake)

            val current = session
            if (current != null) {
                detector.skip(count)
                when (val outcome = current.accept(buffer, count, busy)) {
                    CallSession.Outcome.Going -> continue
                    is CallSession.Outcome.Recorded -> {
                        Reactions.onRecorded(this, current.agent, voice, chime)
                        save(current.agent, outcome.pcm, gate)
                    }
                    CallSession.Outcome.Empty -> {
                        note("No message for ${current.agent} (background noise ${gate.floor.toInt()})")
                        Reactions.onNothing(this, current.agent, voice, chime)
                    }
                }
                session = null
                OgionState.setRecordingFor(null)
                continue
            }
            if (busy) {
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
            val check = if (loud && NameCheck.needsTranscript(detection.agent, detection.path, sound)) {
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
            note("Call: $details")
            Reactions.onCalled(this, detection, voice, chime)
            if (detection.agent.connected) {
                val initial = if (detection.path == CallPath.CONTINUOUS) {
                    ring.since(detection.nameEndSample - NAME_MARGIN_SAMPLES)
                } else {
                    ShortArray(0)
                }
                session = CallSession(detection.agent, detection.path, gate, initial)
                OgionState.setRecordingFor(detection.agent)
            }
        }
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
        private const val TEST_MICROPHONE = "microphone"
        private const val TAG = "Ogion"
        private const val COOLDOWN_MS = 1_500L
        private const val JOIN_TIMEOUT_MS = 2_000L
        /** How much audio to keep in memory to start the voice note right after the name. */
        private const val RING_SECONDS = 10
        private const val PROBE_CHUNKS = 50
        /**
         * When continuous, the voice note starts a moment before the end of the name according to
         * Vosk: better a fragment of "zed" than the start of the first word cut off.
         */
        private const val NAME_MARGIN_SAMPLES = SAMPLE_RATE * 80 / 1000
        /** How much audio before the name to look at for silence: more than what [NameCheck] needs. */
        private const val SOUND_BEFORE_SAMPLES = SAMPLE_RATE * 3L
    }
}

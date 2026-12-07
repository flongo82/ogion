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
import io.github.flongo82.ogion.wakeword.CallPath
import io.github.flongo82.ogion.wakeword.VoskDetector
import io.github.flongo82.ogion.wakeword.VoskModelInstaller
import io.github.flongo82.ogion.wakeword.WakeWords
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The foreground service that listens: it keeps the microphone open, passes the audio to Vosk and,
 * when it hears a name, calls the agent and records the message. Android shows its notification
 * while it is active.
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
            val modelDir = VoskModelInstaller.install(this)
            VoskDetector(modelDir, WakeWords.loadDecoys(assets)).use { detector ->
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
            probe?.accept(buffer, count, detector, gate, session != null)
            // While an agent replies, or Ogion plays a sound, the microphone hears them too.
            val busy = voice?.isBusy == true || chime.isBusy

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

            gate.accept(buffer, count)
            val detection = detector.accept(buffer, count)
            OgionState.setHeard(detector.lastHeard)
            val now = SystemClock.elapsedRealtime()
            if (detection == null || now - lastCall <= COOLDOWN_MS) continue
            lastCall = now
            val sinceName = (ring.position - detection.nameEndSample) * 1000 / SAMPLE_RATE
            note("Call: ${detection.agent}, ${detection.path}, «${detection.heard}», name ended $sinceName ms ago")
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
     */
    private class Probe(private val note: (String, Boolean) -> Unit, private val power: PowerManager) {
        private var chunks = 0
        private var peak = 0
        private var sumSquares = 0.0
        private var samples = 0L
        private var finals = 0
        private var workNanos = 0L
        private var windowStart = System.nanoTime()

        fun worked(nanos: Long) {
            workNanos += nanos
        }

        fun accept(buffer: ShortArray, count: Int, detector: VoskDetector, gate: SpeechGate, inSession: Boolean) {
            for (i in 0 until count) {
                val v = buffer[i].toInt()
                peak = maxOf(peak, kotlin.math.abs(v))
                sumSquares += v.toDouble() * v
            }
            samples += count
            if (++chunks < PROBE_CHUNKS) return
            val rms = kotlin.math.sqrt(sumSquares / samples).toInt()
            val now = System.nanoTime()
            val window = (now - windowStart) / 1e9
            note(
                "Probe: screen ${if (power.isInteractive) "on" else "off"}, mean level $rms, peak $peak, " +
                    "floor ${gate.floor.toInt()}, work ${workNanos * 100 / (now - windowStart)}%, " +
                    "window ${"%.1f".format(window)} s, phrases closed ${detector.finals - finals}, " +
                    "last «${detector.lastFinal}», session $inSession",
                true,
            )
            windowStart = now
            workNanos = 0
            finals = detector.finals
            chunks = 0
            peak = 0
            sumSquares = 0.0
            samples = 0
        }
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
    }
}

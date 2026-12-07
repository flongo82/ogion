package io.github.flongo82.ogion.listening

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.agents.Reactions
import io.github.flongo82.ogion.agents.Voice
import io.github.flongo82.ogion.notifications.Notifications
import io.github.flongo82.ogion.wakeword.VoskDetector
import io.github.flongo82.ogion.wakeword.VoskModelInstaller
import io.github.flongo82.ogion.wakeword.WakeWords
import kotlin.concurrent.thread

/**
 * The foreground service that listens: it keeps the microphone open, passes the audio to Vosk and,
 * when it hears a name, calls the agent. Android shows its notification while it is active.
 */
class ListeningService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var voice: Voice? = null
    private val main = Handler(Looper.getMainLooper())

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
        if (!running) startListening()
        return START_STICKY
    }

    /** Android does not let the microphone open from the background: we ask to tap the notification. */
    private fun refuseFromBackground(e: Exception): Int {
        Log.w(TAG, "Listening start refused", e)
        Notifications.showResume(this)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun startListening() {
        running = true
        OgionState.setStatus(OgionState.Status.PREPARING)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ogion:listening")
            .apply { setReferenceCounted(false); acquire() }
        voice = Voice(this)
        worker = thread(name = "ogion-listening") { listen() }
    }

    private fun listen() {
        try {
            val modelDir = VoskModelInstaller.install(this)
            VoskDetector(modelDir, WakeWords.loadDecoys(assets)).use { detector ->
                Microphone().use { mic ->
                    mic.start()
                    OgionState.setStatus(OgionState.Status.LISTENING)
                    val buffer = ShortArray(CHUNK_SAMPLES)
                    var lastCall = 0L
                    var muted = false
                    while (running) {
                        val count = mic.read(buffer)
                        if (count < 0) error("Microphone read failed ($count)")
                        // While an agent replies the microphone hears its voice: we do not pass it to Vosk.
                        if (voice?.isBusy == true) {
                            muted = true
                            continue
                        }
                        if (muted) {
                            detector.reset()
                            muted = false
                        }
                        val detection = detector.accept(buffer, count)
                        OgionState.setHeard(detector.lastHeard)
                        val now = SystemClock.elapsedRealtime()
                        if (detection != null && now - lastCall > COOLDOWN_MS) {
                            lastCall = now
                            Reactions.onCalled(this, detection, voice)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Listening interrupted", e)
            OgionState.setError(e.message ?: e.javaClass.simpleName)
            Notifications.showError(this, e.message ?: e.javaClass.simpleName)
            main.post { stopListening() }
        }
    }

    private fun stopListening() {
        running = false
        worker?.join(JOIN_TIMEOUT_MS)
        worker = null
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
        releaseWakeLock()
        OgionState.setStatus(OgionState.Status.STOPPED)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.flongo82.ogion.STOP"
        private const val TAG = "Ogion"
        private const val COOLDOWN_MS = 1_500L
        private const val JOIN_TIMEOUT_MS = 1_000L
    }
}

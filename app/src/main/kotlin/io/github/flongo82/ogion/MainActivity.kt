package io.github.flongo82.ogion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import io.github.flongo82.ogion.listening.ListeningService
import io.github.flongo82.ogion.recording.VoiceNotes
import io.github.flongo82.ogion.telegram.Delivery
import io.github.flongo82.ogion.telegram.Telegram
import java.io.File
import io.github.flongo82.ogion.ui.MainScreen
import io.github.flongo82.ogion.ui.theme.OgionTheme

class MainActivity : ComponentActivity() {
    private val batteryUnrestricted = mutableStateOf(true)
    private val micDenied = mutableStateOf(false)
    private val playing = mutableStateOf<File?>(null)
    private var player: MediaPlayer? = null

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            micDenied.value = !hasPermission(Manifest.permission.RECORD_AUDIO)
            if (!micDenied.value) startListening()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        VoiceNotes.load(this)
        Telegram.start(this)
        setContent {
            OgionTheme {
                Scaffold { padding ->
                    val status by OgionState.status.collectAsState()
                    val heard by OgionState.heard.collectAsState()
                    val calls by OgionState.calls.collectAsState()
                    val error by OgionState.error.collectAsState()
                    val recordingFor by OgionState.recordingFor.collectAsState()
                    val silenced by OgionState.silenced.collectAsState()
                    val notes by VoiceNotes.notes.collectAsState()
                    val telegram by Telegram.state.collectAsState()
                    val sazed by Telegram.sazed.collectAsState()
                    val telegramError by Telegram.error.collectAsState()
                    MainScreen(
                        status = status,
                        heard = heard,
                        calls = calls,
                        recordingFor = recordingFor,
                        silenced = silenced,
                        notes = notes,
                        playing = playing.value,
                        telegram = telegram,
                        sazed = sazed,
                        telegramError = telegramError,
                        error = error,
                        micDenied = micDenied.value,
                        batteryUnrestricted = batteryUnrestricted.value,
                        version = version,
                        onStart = ::requestStart,
                        onStop = ::stopListening,
                        onBattery = ::askBatteryExemption,
                        onOpenSettings = ::openAppSettings,
                        onPlay = ::togglePlay,
                        onDelete = { file -> stopPlaying(); VoiceNotes.delete(this, file) },
                        onSend = { note -> Delivery.send(this, note) },
                        modifier = Modifier.padding(padding),
                    )
                }
            }
        }
        if (startTest(intent)) return
        // If listening was on (before a reboot or an update), opening the app resumes it.
        if (Prefs.listeningWanted(this) && hasPermission(Manifest.permission.RECORD_AUDIO) &&
            OgionState.status.value == OgionState.Status.STOPPED
        ) {
            startListening()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startTest(intent)
    }

    /**
     * Only in the development build: listens to a test file instead of the microphone, to test
     * the whole path on the phone without speaking (see dev/test-audio.sh), or sends a written
     * phrase to Bartimaeus (see dev/test-ha.sh).
     */
    private fun startTest(intent: Intent?): Boolean {
        val audio = intent?.getStringExtra(ListeningService.EXTRA_TEST_AUDIO)
        val text = intent?.getStringExtra(ListeningService.EXTRA_TEST_TEXT)
        if (audio == null && text == null) return false
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return false
        val service = Intent(this, ListeningService::class.java)
        audio?.let { service.putExtra(ListeningService.EXTRA_TEST_AUDIO, it) }
        text?.let { service.putExtra(ListeningService.EXTRA_TEST_TEXT, it) }
        ContextCompat.startForegroundService(this, service)
        return true
    }

    override fun onStop() {
        super.onStop()
        stopPlaying()
    }

    private fun togglePlay(file: File) {
        val wasPlaying = playing.value == file
        stopPlaying()
        if (wasPlaying) return
        val newPlayer = MediaPlayer()
        try {
            newPlayer.setDataSource(file.path)
            newPlayer.setOnCompletionListener { stopPlaying() }
            newPlayer.prepare()
            newPlayer.start()
        } catch (e: Exception) {
            Log.w("Ogion", "Cannot play ${file.name}", e)
            newPlayer.release()
            return
        }
        player = newPlayer
        playing.value = file
    }

    private fun stopPlaying() {
        player?.release()
        player = null
        playing.value = null
    }

    override fun onResume() {
        super.onResume()
        batteryUnrestricted.value =
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestStart() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::hasPermission)
        if (needed.isEmpty()) startListening() else permissionRequest.launch(needed.toTypedArray())
    }

    private fun startListening() {
        Prefs.setListeningWanted(this, true)
        ContextCompat.startForegroundService(this, Intent(this, ListeningService::class.java))
    }

    private fun stopListening() {
        Prefs.setListeningWanted(this, false)
        startService(Intent(this, ListeningService::class.java).setAction(ListeningService.ACTION_STOP))
    }

    @SuppressLint("BatteryLife") // personal app: it must be able to listen all the time
    private fun askBatteryExemption() {
        startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()),
        )
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}

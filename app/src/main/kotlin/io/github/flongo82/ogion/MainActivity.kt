package io.github.flongo82.ogion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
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
import io.github.flongo82.ogion.ui.MainScreen
import io.github.flongo82.ogion.ui.theme.OgionTheme

class MainActivity : ComponentActivity() {
    private val batteryUnrestricted = mutableStateOf(true)
    private val micDenied = mutableStateOf(false)

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            micDenied.value = !hasPermission(Manifest.permission.RECORD_AUDIO)
            if (!micDenied.value) startListening()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        setContent {
            OgionTheme {
                Scaffold { padding ->
                    val status by OgionState.status.collectAsState()
                    val heard by OgionState.heard.collectAsState()
                    val calls by OgionState.calls.collectAsState()
                    val error by OgionState.error.collectAsState()
                    MainScreen(
                        status = status,
                        heard = heard,
                        calls = calls,
                        error = error,
                        micDenied = micDenied.value,
                        batteryUnrestricted = batteryUnrestricted.value,
                        version = version,
                        onStart = ::requestStart,
                        onStop = ::stopListening,
                        onBattery = ::askBatteryExemption,
                        onOpenSettings = ::openAppSettings,
                        modifier = Modifier.padding(padding),
                    )
                }
            }
        }
        // If listening was on (before a reboot or an update), opening the app resumes it.
        if (Prefs.listeningWanted(this) && hasPermission(Manifest.permission.RECORD_AUDIO) &&
            OgionState.status.value == OgionState.Status.STOPPED
        ) {
            startListening()
        }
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

package io.github.flongo82.ogion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.flongo82.ogion.OgionState
import io.github.flongo82.ogion.OgionState.Status
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.recording.VoiceNotes
import io.github.flongo82.ogion.telegram.Telegram
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

@Composable
fun MainScreen(
    status: Status,
    heard: String,
    calls: List<OgionState.Call>,
    recordingFor: Agent?,
    silenced: Boolean,
    notes: List<VoiceNotes.Note>,
    playing: File?,
    telegram: Telegram.State,
    sazed: Telegram.Sazed,
    telegramError: String?,
    error: String?,
    micDenied: Boolean,
    batteryUnrestricted: Boolean,
    version: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onBattery: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlay: (File) -> Unit,
    onDelete: (File) -> Unit,
    onSend: (VoiceNotes.Note) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(R.string.tagline),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ListeningCard(status, heard, recordingFor, silenced, error, micDenied, onStart, onStop, onOpenSettings)
        if (!batteryUnrestricted) BatteryCard(onBattery)
        val canSend = telegram is Telegram.State.Ready && sazed is Telegram.Sazed.Verified
        NotesCard(notes, playing, canSend, onPlay, onDelete, onSend)
        TelegramCard(telegram, sazed, telegramError)
        CallsCard(calls)
        Text(
            stringResource(R.string.version, version),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ListeningCard(
    status: Status,
    heard: String,
    recordingFor: Agent?,
    silenced: Boolean,
    error: String?,
    micDenied: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when (status) {
                Status.STOPPED -> R.string.status_stopped
                Status.PREPARING -> R.string.status_preparing
                Status.LISTENING -> R.string.status_listening
            }
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            if (status == Status.LISTENING && silenced) {
                Text(
                    stringResource(R.string.silenced),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (status == Status.LISTENING && recordingFor != null) {
                Text(
                    stringResource(R.string.recording_for, recordingFor.displayName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (status == Status.LISTENING) {
                Text(
                    stringResource(R.string.heard, heard.ifEmpty { "…" }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (error != null) {
                Text(stringResource(R.string.error_text, error), color = MaterialTheme.colorScheme.error)
            }
            if (micDenied && status == Status.STOPPED) {
                Text(stringResource(R.string.mic_denied), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.open_settings)) }
            }
            if (status == Status.STOPPED) {
                Button(onClick = onStart) { Text(stringResource(R.string.action_start)) }
            } else {
                OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop_listening)) }
            }
        }
    }
}

@Composable
private fun BatteryCard(onBattery: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.battery_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.battery_text), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onBattery) { Text(stringResource(R.string.battery_action)) }
        }
    }
}

@Composable
private fun NotesCard(
    notes: List<VoiceNotes.Note>,
    playing: File?,
    canSend: Boolean,
    onPlay: (File) -> Unit,
    onDelete: (File) -> Unit,
    onSend: (VoiceNotes.Note) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.notes_title), style = MaterialTheme.typography.titleMedium)
            if (notes.isEmpty()) {
                Text(
                    stringResource(R.string.notes_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            notes.forEach { note ->
                val time = timeFormat.format(Instant.ofEpochMilli(note.timeMillis).atZone(ZoneId.systemDefault()))
                val seconds = (note.durationMs + 500) / 1000
                Column {
                    Text(
                        "$time  ${note.agent.displayName}  ${seconds / 60}:${"%02d".format(seconds % 60)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(
                            when (note.status) {
                                VoiceNotes.Status.WAITING -> R.string.notes_waiting
                                VoiceNotes.Status.READY -> R.string.notes_ready
                                VoiceNotes.Status.SENDING -> R.string.notes_sending
                                VoiceNotes.Status.SENT -> R.string.notes_sent
                                VoiceNotes.Status.FAILED -> R.string.notes_failed
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (note.status == VoiceNotes.Status.FAILED) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row {
                        val sendable = note.status == VoiceNotes.Status.READY || note.status == VoiceNotes.Status.FAILED
                        if (canSend && sendable && note.agent.connected) {
                            TextButton(onClick = { onSend(note) }) { Text(stringResource(R.string.notes_send)) }
                        }
                        TextButton(onClick = { onPlay(note.file) }) {
                            Text(stringResource(if (playing == note.file) R.string.notes_stop else R.string.notes_play))
                        }
                        TextButton(onClick = { onDelete(note.file) }) { Text(stringResource(R.string.notes_delete)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallsCard(calls: List<OgionState.Call>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.calls_title), style = MaterialTheme.typography.titleMedium)
            if (calls.isEmpty()) {
                Text(
                    stringResource(R.string.calls_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            calls.forEach { call ->
                val time = timeFormat.format(Instant.ofEpochMilli(call.timeMillis).atZone(ZoneId.systemDefault()))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(time, style = MaterialTheme.typography.bodyMedium)
                    Text(call.agent.displayName, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "«${call.heard}»",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

package io.github.flongo82.ogion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.flongo82.ogion.R
import io.github.flongo82.ogion.telegram.SazedBot
import io.github.flongo82.ogion.telegram.Telegram
import io.github.flongo82.ogion.telegram.Telegram.State

/**
 * The Telegram sign-in, one step at a time as TDLib asks for it: keys, number, code,
 * password. The values are typed here and go only to Telegram; none ends up in the logs.
 */
@Composable
fun TelegramCard(state: State, sazed: Telegram.Sazed, error: String?, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.telegram_title), style = MaterialTheme.typography.titleMedium)
            when (state) {
                State.NoKeys -> KeysForm()
                State.Starting -> Hint(stringResource(R.string.telegram_starting))
                State.WaitPhone -> {
                    SingleField(
                        text = stringResource(R.string.telegram_phone_text),
                        label = stringResource(R.string.telegram_phone),
                        keyboard = KeyboardType.Phone,
                        action = stringResource(R.string.telegram_send_code),
                        onSubmit = Telegram::submitPhone,
                    )
                    TextButton(onClick = Telegram::changeKeys) { Text(stringResource(R.string.telegram_change_keys)) }
                }
                is State.WaitCode -> SingleField(
                    text = stringResource(R.string.telegram_code_text, state.where),
                    label = stringResource(R.string.telegram_code),
                    keyboard = KeyboardType.Number,
                    action = stringResource(R.string.telegram_login),
                    onSubmit = Telegram::submitCode,
                )
                is State.WaitPassword -> SingleField(
                    text = stringResource(R.string.telegram_password_text) +
                        if (state.hint.isNotBlank()) "\n" + stringResource(R.string.telegram_password_hint, state.hint) else "",
                    label = stringResource(R.string.telegram_password),
                    keyboard = KeyboardType.Password,
                    secret = true,
                    action = stringResource(R.string.telegram_login),
                    onSubmit = Telegram::submitPassword,
                )
                State.WaitEmail -> SingleField(
                    text = stringResource(R.string.telegram_email_text),
                    label = stringResource(R.string.telegram_email),
                    keyboard = KeyboardType.Email,
                    action = stringResource(R.string.telegram_next),
                    onSubmit = Telegram::submitEmail,
                )
                State.WaitEmailCode -> SingleField(
                    text = stringResource(R.string.telegram_email_code_text),
                    label = stringResource(R.string.telegram_code),
                    keyboard = KeyboardType.Number,
                    action = stringResource(R.string.telegram_login),
                    onSubmit = Telegram::submitEmailCode,
                )
                is State.Ready -> {
                    Text(
                        if (state.name.isBlank()) stringResource(R.string.telegram_ready_anonymous)
                        else stringResource(R.string.telegram_ready, state.name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    SazedLine(sazed)
                    TextButton(onClick = Telegram::logOut) { Text(stringResource(R.string.telegram_log_out)) }
                }
                is State.Unsupported -> {
                    Text(stringResource(R.string.telegram_unsupported, state.what), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = Telegram::logOut) { Text(stringResource(R.string.telegram_log_out)) }
                }
                State.Closing -> Hint(stringResource(R.string.telegram_closing))
            }
            if (error != null) {
                Text(stringResource(R.string.telegram_error, error), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun KeysForm() {
    var apiId by rememberSaveable { mutableStateOf("") }
    // api_hash and password only in memory: rememberSaveable would save them in the activity state.
    var apiHash by remember { mutableStateOf("") }
    Text(stringResource(R.string.telegram_keys_text), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = apiId,
        onValueChange = { apiId = it.filter(Char::isDigit) },
        label = { Text(stringResource(R.string.telegram_api_id)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = apiHash,
        onValueChange = { apiHash = it.trim() },
        label = { Text(stringResource(R.string.telegram_api_hash)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    val id = apiId.toIntOrNull()
    Button(
        onClick = {
            if (id != null) Telegram.saveKeys(id, apiHash)
            apiHash = ""
        },
        enabled = id != null && id > 0 && apiHash.length >= 16,
    ) { Text(stringResource(R.string.telegram_save_keys)) }
}

@Composable
private fun SingleField(
    text: String,
    label: String,
    keyboard: KeyboardType,
    action: String,
    onSubmit: (String) -> Unit,
    secret: Boolean = false,
) {
    // The field is cleared at every step; only in memory, because it can be the password.
    var value by remember(label, text) { mutableStateOf("") }
    Text(text, style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = value,
        onValueChange = { value = it },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            onSubmit(value)
            if (secret) value = ""
        },
        enabled = value.isNotBlank(),
    ) { Text(action) }
}

@Composable
private fun SazedLine(sazed: Telegram.Sazed) {
    val name = SazedBot.USERNAME
    when (sazed) {
        Telegram.Sazed.Unknown -> Hint(stringResource(R.string.sazed_searching, name))
        is Telegram.Sazed.Verified -> Text(
            stringResource(R.string.sazed_verified, name, sazed.userId),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        is Telegram.Sazed.NotPinned -> Text(
            stringResource(R.string.sazed_not_pinned, name, sazed.userId),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        is Telegram.Sazed.Mismatch -> Text(
            stringResource(R.string.sazed_mismatch, name, sazed.userId),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        is Telegram.Sazed.NotFound -> Text(
            stringResource(R.string.sazed_not_found, name, sazed.reason),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        Telegram.Sazed.NotConfigured -> Text(
            stringResource(R.string.sazed_not_configured),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

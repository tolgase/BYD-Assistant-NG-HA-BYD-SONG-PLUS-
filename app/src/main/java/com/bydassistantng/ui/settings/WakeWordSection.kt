package com.bydassistantng.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bydassistantng.R
import com.bydassistantng.ui.AppAlertDialog
import com.bydassistantng.wake.PauseReason
import com.bydassistantng.wake.WakePhrases
import com.bydassistantng.wake.WakeSensitivity
import com.bydassistantng.wake.WakeState
import com.bydassistantng.wake.WakeStatus

/**
 * Song PLUS 1.8.0: the wake word's settings (in a file of its own so the panes change by one line). The switch, and
 * while it is on: the word, how easily it is heard, and what it is doing right now with its counts.
 */
@Composable
internal fun WakeWordSection(viewModel: SettingsViewModel) {
    val wake by viewModel.wakeWord.collectAsState()
    val status by viewModel.wakeStatus.collectAsState()
    var editing by remember { mutableStateOf(false) }

    if (editing) {
        WakeWordDialog(
            initial = wake.shownText,
            onSave = {
                viewModel.setWakeWordText(it)
                editing = false
            },
            onDismiss = { editing = false },
        )
    }

    SettingsSection(stringResource(R.string.wake_group)) {
        row {
            SwitchSetting(
                title = stringResource(R.string.wake_title),
                subtitle = stringResource(R.string.wake_desc),
                note = stringResource(R.string.wake_note),
                checked = wake.enabled,
                onCheckedChange = { viewModel.setWakeWordEnabled(it) },
            )
        }
        if (wake.enabled) {
            row {
                ChoiceSetting(
                    title = stringResource(R.string.wake_word_title),
                    subtitle = stringResource(R.string.wake_word_desc),
                    value = wake.phrases.joinToString(", ") { WakePhrases.display(it) },
                    onClick = { editing = true },
                )
            }
            row {
                StepperSetting(
                    title = stringResource(R.string.wake_sensitivity_title),
                    subtitle = stringResource(R.string.wake_sensitivity_desc),
                    value = wake.sensitivity,
                    range = WakeSensitivity.RANGE,
                    step = 1,
                    valueText = { stringResource(R.string.sensitivity_value, it) },
                    onValueChange = { viewModel.setWakeWordSensitivity(WakeSensitivity.clamp(it)) },
                    resetLabel = stringResource(R.string.sensitivity_reset).takeIf { wake.sensitivity != WakeSensitivity.DEFAULT },
                    onReset = { viewModel.setWakeWordSensitivity(WakeSensitivity.DEFAULT) },
                )
            }
            row {
                SettingRow(
                    title = stringResource(R.string.wake_status_title),
                    subtitle = wakeStateText(status) + "\n" +
                        stringResource(R.string.wake_counts, status.counters.detections, status.counters.falseStarts),
                    trailing = {
                        SettingButton(label = stringResource(R.string.wake_counts_reset), onClick = { viewModel.resetWakeWordCounters() })
                    },
                )
            }
        }
    }
}

/** What the wake word is doing, in a line. OFF while the switch is on means the service that hosts it is not running. */
@Composable
private fun wakeStateText(status: WakeStatus): String = stringResource(
    when (status.state) {
        WakeState.OFF -> R.string.wake_state_service_off
        WakeState.LISTENING -> R.string.wake_state_listening
        WakeState.TRIGGERED -> R.string.wake_state_triggered
        WakeState.COOLDOWN -> R.string.wake_state_cooldown
        WakeState.PAUSED -> when (status.reason) {
            PauseReason.NO_PERMISSION -> R.string.wake_pause_permission
            PauseReason.ENGINE -> R.string.wake_pause_engine
            PauseReason.MIC_ERROR -> R.string.wake_pause_mic
            PauseReason.SILENCED -> R.string.wake_pause_silenced
            PauseReason.SCREEN_OFF -> R.string.wake_pause_screen
            PauseReason.PHONE_CALL -> R.string.wake_pause_call
            PauseReason.ASSISTANT, null -> R.string.wake_pause_assistant
            PauseReason.OTHER_APP -> R.string.wake_pause_other
        }
    },
)

/** Types the word. What cannot be used is said under the field as it is typed, and cannot be saved. */
@Composable
private fun WakeWordDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var input by remember { mutableStateOf(initial) }
    val problem = (WakePhrases.parse(input) as? WakePhrases.Parsed.Invalid)?.problem
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wake_word_title)) },
        text = {
            Column {
                Text(stringResource(R.string.wake_word_desc), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(120) },
                    singleLine = true,
                    isError = problem != null,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                Text(
                    text = when (problem) {
                        null -> stringResource(R.string.wake_word_hint, WakePhrases.DEFAULT)
                        WakePhrases.Problem.EMPTY -> stringResource(R.string.wake_err_empty)
                        WakePhrases.Problem.NOT_LATIN -> stringResource(R.string.wake_err_not_latin)
                        WakePhrases.Problem.TOO_SHORT -> stringResource(R.string.wake_err_too_short)
                        WakePhrases.Problem.TOO_LONG -> stringResource(R.string.wake_err_too_long)
                        WakePhrases.Problem.TOO_MANY -> stringResource(R.string.wake_err_too_many)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                TextButton(onClick = { input = WakePhrases.DEFAULT }) {
                    Text(stringResource(R.string.wake_word_use_default, WakePhrases.DEFAULT))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = problem == null, onClick = { onSave(input) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

package app.gamenative.accessibility.jvpa

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter

/**
 * Screen-reader-first RetroArch Sound Settings dialog mirroring desktop
 * `JVPAGames.exe`'s "Sound settings" (`RetroArch/pilote_son.cfg`).
 */
@Composable
internal fun JvpaSoundSettingsDialog(
    onDismiss: () -> Unit,
    onSaved: (message: String) -> Unit,
) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(JvpaSoundSettings.load(context)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("RetroArch Sound Settings") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "These settings are written to RetroArch/pilote_son.cfg for all installed JVPA games and preserved across updates.",
                    style = MaterialTheme.typography.bodySmall,
                )

                val driverLabel = JvpaSoundSettings.driverLabel(settings.audioDriver)
                OutlinedButton(
                    onClick = {
                        val list = JvpaSoundSettings.AUDIO_DRIVERS
                        val idx = list.indexOfFirst { it.first.equals(settings.audioDriver, ignoreCase = true) }
                        val next = list[(idx + 1) % list.size]
                        settings = settings.copy(audioDriver = next.first)
                        VoxDeckSpeechRouter.announce("Audio driver: ${next.second}")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Audio driver: $driverLabel. Tap to switch driver."
                        },
                ) {
                    Text(
                        text = "Audio driver: $driverLabel",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }

                val syncLabel = JvpaSoundSettings.syncLabel(settings.videoVsync)
                OutlinedButton(
                    onClick = {
                        val next = !settings.videoVsync
                        settings = settings.copy(videoVsync = next)
                        VoxDeckSpeechRouter.announce("Game synchronization: ${JvpaSoundSettings.syncLabel(next)}")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Game synchronization: $syncLabel. Tap to toggle."
                        },
                ) {
                    Text(
                        text = "Sync: $syncLabel",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }

                val latencyLabel = JvpaSoundSettings.latencyLabel(settings.audioLatencyMs)
                OutlinedButton(
                    onClick = {
                        val list = JvpaSoundSettings.LATENCY_OPTIONS
                        val idx = list.indexOfFirst { it.first == settings.audioLatencyMs }
                        val next = list[(idx + 1) % list.size]
                        settings = settings.copy(audioLatencyMs = next.first)
                        VoxDeckSpeechRouter.announce("Sound buffer: ${next.second}")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Sound buffer: $latencyLabel. Tap to change latency."
                        },
                ) {
                    Text(
                        text = "Sound buffer: $latencyLabel",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }

                val rateLabel = JvpaSoundSettings.sampleRateLabel(settings.audioOutRateHz)
                OutlinedButton(
                    onClick = {
                        val list = JvpaSoundSettings.SAMPLE_RATE_OPTIONS
                        val idx = list.indexOfFirst { it.first == settings.audioOutRateHz }
                        val next = list[(idx + 1) % list.size]
                        settings = settings.copy(audioOutRateHz = next.first)
                        VoxDeckSpeechRouter.announce("Sound frequency: ${next.second}")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Sound frequency: $rateLabel. Tap to switch frequency."
                        },
                ) {
                    Text(
                        text = "Frequency: $rateLabel",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = {
                        settings = JvpaSoundSettings.RECOMMENDED
                        VoxDeckSpeechRouter.announce("Restored recommended RetroArch sound settings: XAudio2, audio sync, 64 ms, 48000 Hz.")
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Recommended choices")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val count = JvpaSoundSettings.saveAndApplyAll(context, settings)
                    val msg = if (count > 0) {
                        "RetroArch sound settings saved and applied to $count installed JVPA game${if (count == 1) "" else "s"}."
                    } else {
                        "RetroArch sound settings saved. New JVPA game installs will use these settings."
                    }
                    VoxDeckSpeechRouter.announce(msg)
                    onSaved(msg)
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/**
 * Scrollable full "What's New" viewer mirroring desktop JVPAGames's untruncated
 * changelog panel in the user's selected language.
 */
@Composable
internal fun JvpaWhatsNewDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What's new: $title") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

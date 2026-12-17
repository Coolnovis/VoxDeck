package app.gamenative.accessibility.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gamenative.PrefManager
import app.gamenative.accessibility.input.VoxDeckBuiltInGesturePresets
import app.gamenative.accessibility.input.VoxDeckGestureStore
import app.gamenative.accessibility.input.VoxDeckPlayPadView
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter
import app.gamenative.data.GameSource
import app.gamenative.data.LibraryItem
import app.gamenative.utils.CustomGameScanner
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class PerGameEditorEntry(
    val key: String,
    val title: String,
    val statusBadge: String,
    val sortRank: Int,
)

/**
 * Full-screen, screen-reader-first Global Settings panel for VoxDeck:
 * speech routing & Android TTS voice/rate/pitch, game audio driver,
 * Play Pad mode defaults, per-game preset toggle, global/per-game gesture editor,
 * and JSON profile export/import.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoxDeckGlobalSettingsDialog(
    onDismiss: () -> Unit,
    libraryItems: List<LibraryItem> = emptyList(),
    currentGameKey: String? = null,
    currentGameTitle: String? = null,
    onOpenAdvancedSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        VoxDeckSpeechRouter.init(context)
        VoxDeckGestureStore.init(context)
    }

    val gestureConfig by VoxDeckGestureStore.configFlow.collectAsStateWithLifecycle()
    val globalResolved = remember(gestureConfig) {
        VoxDeckBuiltInGesturePresets.resolve(gestureConfig, null)
    }

    var preferredBackend by remember { mutableStateOf(VoxDeckSpeechRouter.preferredBackend) }
    var useSystemTts by remember { mutableStateOf(VoxDeckSpeechRouter.useSystemTtsSettings) }
    var ttsEngine by remember { mutableStateOf(VoxDeckSpeechRouter.ttsEnginePackage) }
    var ttsVoice by remember { mutableStateOf(VoxDeckSpeechRouter.ttsVoiceName) }
    var speechRate by remember { mutableFloatStateOf(VoxDeckSpeechRouter.speechRate) }
    var speechPitch by remember { mutableFloatStateOf(VoxDeckSpeechRouter.speechPitch) }
    var speechStatus by remember { mutableStateOf(VoxDeckSpeechRouter.describeStatus()) }

    var audioDriver by remember { mutableStateOf(PrefManager.audioDriver) }
    var lowLatencyAudio by remember { mutableStateOf(PrefManager.pulseaudioLowLatency) }
    var settingsNotice by remember { mutableStateOf("") }

    var showEnginePicker by remember { mutableStateOf(false) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var gestureEditorTarget by remember { mutableStateOf<Pair<String?, String?>?>(null) }
    var showPerGamePicker by remember { mutableStateOf(false) }
    var showImportJsonDialog by remember { mutableStateOf(false) }
    var confirmResetAll by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        VoxDeckSpeechRouter.announce("VoxDeck Global Settings")
        onDispose {}
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Scaffold(
                topBar = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "VoxDeck Global Settings",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.semantics { contentDescription = "Close global settings" },
                            ) {
                                Text("Close", modifier = Modifier.clearAndSetSemantics {})
                            }
                        }
                        HorizontalDivider()
                    }
                },
            ) { paddingValues ->
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    if (settingsNotice.isNotBlank()) {
                        item(key = "settings_notice") {
                            Text(
                                text = settingsNotice,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }

                    // --- Section 1: Speech & Screen Reader ---
                    item(key = "hdr_speech") {
                        Text(
                            text = "Speech & Screen Reader",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                    }

                    item(key = "speech_backend_toggle") {
                        OutlinedButton(
                            onClick = {
                                val next = if (preferredBackend == VoxDeckSpeechRouter.PreferredBackend.SCREEN_READER) {
                                    VoxDeckSpeechRouter.PreferredBackend.ANDROID_TTS
                                } else {
                                    VoxDeckSpeechRouter.PreferredBackend.SCREEN_READER
                                }
                                preferredBackend = next
                                VoxDeckSpeechRouter.setPreferredBackend(context, next)
                                speechStatus = VoxDeckSpeechRouter.describeStatus()
                                VoxDeckSpeechRouter.announce("Speech output set to ${next.label}")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Game Speech Output: ${preferredBackend.label}")
                        }
                    }

                    item(key = "speech_status_card") {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
                        ) {
                            Text(
                                text = speechStatus,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    item(key = "speech_actions_row") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Button(
                                onClick = {
                                    speechStatus = "Testing speech…"
                                    scope.launch {
                                        VoxDeckSpeechRouter.reconnectIfNeeded(context)
                                        delay(1200)
                                        val backend = VoxDeckSpeechRouter.activeBackend().name
                                        VoxDeckSpeechRouter.announce("VoxDeck speech test using $backend.")
                                        speechStatus = VoxDeckSpeechRouter.describeStatus()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Test Speech")
                            }
                            OutlinedButton(
                                onClick = {
                                    speechStatus = "Reconnecting screen reader…"
                                    scope.launch {
                                        VoxDeckSpeechRouter.forceReconnectScreenReader(context)
                                        delay(1200)
                                        speechStatus = VoxDeckSpeechRouter.describeStatus()
                                        VoxDeckSpeechRouter.announce("Reconnected speech check complete.")
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Reconnect Reader")
                            }
                        }
                    }

                    item(key = "use_system_tts_toggle") {
                        OutlinedButton(
                            onClick = {
                                val next = !useSystemTts
                                useSystemTts = next
                                VoxDeckSpeechRouter.setUseSystemTtsSettings(context, next)
                                speechStatus = VoxDeckSpeechRouter.describeStatus()
                                settingsNotice = if (next) {
                                    "Following Android system TTS speed and voice."
                                } else {
                                    "Using custom VoxDeck TTS engine, voice, speed, and pitch."
                                }
                                VoxDeckSpeechRouter.announce(settingsNotice)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Use Android System TTS Speed & Voice: ${if (useSystemTts) "On" else "Off"}",
                            )
                        }
                    }

                    if (!useSystemTts) {
                        item(key = "custom_tts_engine") {
                            val engineLabel = remember(ttsEngine) {
                                if (ttsEngine.isBlank()) {
                                    "System Default"
                                } else {
                                    VoxDeckSpeechRouter.availableTtsEngines()
                                        .firstOrNull { it.packageName == ttsEngine }
                                        ?.label ?: ttsEngine
                                }
                            }
                            OutlinedButton(
                                onClick = { showEnginePicker = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Android TTS Engine: $engineLabel")
                            }
                        }

                        item(key = "custom_tts_voice") {
                            val voiceLabel = ttsVoice.ifBlank { "Engine Default" }
                            OutlinedButton(
                                onClick = { showVoicePicker = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Android TTS Voice: $voiceLabel")
                            }
                        }

                        item(key = "custom_tts_rate") {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Speech Rate: ${"%.2fx".format(speechRate)}",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Slider(
                                        value = speechRate,
                                        onValueChange = { raw ->
                                            val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.5f, 3.0f)
                                            speechRate = snapped
                                        },
                                        onValueChangeFinished = {
                                            VoxDeckSpeechRouter.setSavedSpeechRate(context, speechRate)
                                            speechStatus = VoxDeckSpeechRouter.describeStatus()
                                        },
                                        valueRange = 0.5f..3.0f,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Speech rate slider, ${"%.2fx".format(speechRate)}"
                                        },
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                val next = ((speechRate - 0.1f) * 20f).roundToInt() / 20f
                                                speechRate = next.coerceIn(0.5f, 3.0f)
                                                VoxDeckSpeechRouter.setSavedSpeechRate(context, speechRate)
                                                VoxDeckSpeechRouter.announce("Speech rate ${"%.2fx".format(speechRate)}")
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Slower (-0.1x)")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val next = ((speechRate + 0.1f) * 20f).roundToInt() / 20f
                                                speechRate = next.coerceIn(0.5f, 3.0f)
                                                VoxDeckSpeechRouter.setSavedSpeechRate(context, speechRate)
                                                VoxDeckSpeechRouter.announce("Speech rate ${"%.2fx".format(speechRate)}")
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Faster (+0.1x)")
                                        }
                                    }
                                }
                            }
                        }

                        item(key = "custom_tts_pitch") {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Speech Pitch: ${"%.2fx".format(speechPitch)}",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Slider(
                                        value = speechPitch,
                                        onValueChange = { raw ->
                                            val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.5f, 2.0f)
                                            speechPitch = snapped
                                        },
                                        onValueChangeFinished = {
                                            VoxDeckSpeechRouter.setSavedSpeechPitch(context, speechPitch)
                                        },
                                        valueRange = 0.5f..2.0f,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Speech pitch slider, ${"%.2fx".format(speechPitch)}"
                                        },
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                val next = ((speechPitch - 0.1f) * 20f).roundToInt() / 20f
                                                speechPitch = next.coerceIn(0.5f, 2.0f)
                                                VoxDeckSpeechRouter.setSavedSpeechPitch(context, speechPitch)
                                                VoxDeckSpeechRouter.announce("Pitch ${"%.2fx".format(speechPitch)}")
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Lower (-0.1x)")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val next = ((speechPitch + 0.1f) * 20f).roundToInt() / 20f
                                                speechPitch = next.coerceIn(0.5f, 2.0f)
                                                VoxDeckSpeechRouter.setSavedSpeechPitch(context, speechPitch)
                                                VoxDeckSpeechRouter.announce("Pitch ${"%.2fx".format(speechPitch)}")
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Higher (+0.1x)")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // --- Section 2: Game Audio ---
                    item(key = "hdr_audio") {
                        Text(
                            text = "Game Audio",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .semantics { heading() },
                        )
                    }

                    item(key = "audio_driver_picker") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            listOf("pulseaudio" to "PulseAudio (Recommended)", "alsa" to "ALSA").forEach { (id, label) ->
                                FilterChip(
                                    selected = audioDriver == id,
                                    onClick = {
                                        audioDriver = id
                                        PrefManager.audioDriver = id
                                        settingsNotice = "Default audio driver set to $label for new containers."
                                        VoxDeckSpeechRouter.announce(settingsNotice)
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    item(key = "low_latency_audio_toggle") {
                        OutlinedButton(
                            onClick = {
                                val next = !lowLatencyAudio
                                lowLatencyAudio = next
                                PrefManager.pulseaudioLowLatency = next
                                settingsNotice = if (next) "Low-latency audio enabled." else "Low-latency audio disabled."
                                VoxDeckSpeechRouter.announce(settingsNotice)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Low-Latency Audio (PulseAudio): ${if (lowLatencyAudio) "On" else "Off"}")
                        }
                    }

                    // --- Section 3: Touch Play Pad & Gestures ---
                    item(key = "hdr_gestures") {
                        Text(
                            text = "Touch Play Pad & Gestures",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .semantics { heading() },
                        )
                    }

                    item(key = "default_pad_mode") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Default Play Pad Mode (${globalResolved.padMode.label})",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                VoxDeckPlayPadView.PadMode.entries.forEach { padMode ->
                                    FilterChip(
                                        selected = globalResolved.padMode == padMode,
                                        onClick = {
                                            VoxDeckGestureStore.saveGlobalProfile(
                                                context,
                                                gestureConfig.globalProfile.copy(padModeOverride = padMode.name),
                                            )
                                            settingsNotice = "Default play pad mode set to ${padMode.label}"
                                            VoxDeckSpeechRouter.announce(settingsNotice)
                                        },
                                        label = { Text(padMode.label) },
                                    )
                                }
                            }
                        }
                    }

                    item(key = "builtin_presets_toggle") {
                        OutlinedButton(
                            onClick = {
                                val next = !gestureConfig.useBuiltInGamePresets
                                VoxDeckGestureStore.setUseBuiltInPresets(context, next)
                                settingsNotice = if (next) {
                                    "Built-in per-game presets enabled (Crazy Party, AudioDisc, JVPA, etc.)."
                                } else {
                                    "Built-in per-game presets disabled; games use your global and custom profiles."
                                }
                                VoxDeckSpeechRouter.announce(settingsNotice)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Built-In Per-Game Gesture Presets: ${if (gestureConfig.useBuiltInGamePresets) "On" else "Off"}",
                            )
                        }
                    }

                    if (!currentGameKey.isNullOrBlank()) {
                        item(key = "edit_current_game_gestures") {
                            Button(
                                onClick = { gestureEditorTarget = currentGameKey to currentGameTitle },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Edit Gestures for ${currentGameTitle ?: currentGameKey}")
                            }
                        }
                    }

                    item(key = "edit_global_gestures") {
                        Button(
                            onClick = { gestureEditorTarget = null to null },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Edit Global Gestures")
                        }
                    }

                    item(key = "edit_per_game_gestures") {
                        OutlinedButton(
                            onClick = { showPerGamePicker = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Per-Game Gesture Profiles (${gestureConfig.perGameProfiles.size} customized)")
                        }
                    }

                    item(key = "export_import_row") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(VoxDeckGestureStore.exportJson()))
                                    settingsNotice = "Copied gesture profiles JSON to clipboard."
                                    VoxDeckSpeechRouter.announce(settingsNotice)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Export JSON")
                            }
                            OutlinedButton(
                                onClick = { showImportJsonDialog = true },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Import JSON")
                            }
                        }
                    }

                    item(key = "reset_all_gestures") {
                        OutlinedButton(
                            onClick = { confirmResetAll = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Reset All Gesture Profiles", color = MaterialTheme.colorScheme.error)
                        }
                    }

                    if (onOpenAdvancedSettings != null) {
                        item(key = "hdr_advanced") {
                            Text(
                                text = "Engine & Compatibility",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .semantics { heading() },
                            )
                        }
                        item(key = "open_advanced_settings") {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenAdvancedSettings()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Open Advanced Engine Settings")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEnginePicker) {
        val engines = remember(showEnginePicker) { VoxDeckSpeechRouter.availableTtsEngines() }
        AlertDialog(
            onDismissRequest = { showEnginePicker = false },
            title = { Text("Select Android TTS Engine", modifier = Modifier.semantics { heading() }) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "sys_default") {
                        OutlinedButton(
                            onClick = {
                                ttsEngine = ""
                                ttsVoice = ""
                                VoxDeckSpeechRouter.setTtsEngine(context, "")
                                speechStatus = VoxDeckSpeechRouter.describeStatus()
                                showEnginePicker = false
                                VoxDeckSpeechRouter.announce("TTS engine set to system default")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("System Default Engine${if (ttsEngine.isEmpty()) " (Selected)" else ""}")
                        }
                    }
                    items(engines, key = { it.packageName }) { option ->
                        OutlinedButton(
                            onClick = {
                                ttsEngine = option.packageName
                                ttsVoice = ""
                                VoxDeckSpeechRouter.setTtsEngine(context, option.packageName)
                                speechStatus = VoxDeckSpeechRouter.describeStatus()
                                showEnginePicker = false
                                VoxDeckSpeechRouter.announce("TTS engine set to ${option.label}")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val suffix = if (option.packageName == ttsEngine) " (Selected)" else ""
                            Text("${option.label}$suffix")
                        }
                    }
                    if (engines.isEmpty()) {
                        item(key = "no_engines") {
                            Text("No TTS engines reported yet. Tap Test Speech first, then reopen.")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showEnginePicker = false }) { Text("Close") }
            },
        )
    }

    if (showVoicePicker) {
        var voiceFilter by remember { mutableStateOf("") }
        val allVoices = remember(showVoicePicker) { VoxDeckSpeechRouter.availableTtsVoices() }
        val filteredVoices = remember(allVoices, voiceFilter) {
            val q = voiceFilter.trim()
            if (q.isEmpty()) {
                allVoices.take(80)
            } else {
                allVoices.filter {
                    it.displayLabel.contains(q, ignoreCase = true) || it.localeTag.contains(q, ignoreCase = true)
                }.take(80)
            }
        }
        AlertDialog(
            onDismissRequest = { showVoicePicker = false },
            title = { Text("Select Android TTS Voice", modifier = Modifier.semantics { heading() }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = voiceFilter,
                        onValueChange = { voiceFilter = it },
                        label = { Text("Filter voices by name or language") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp),
                    ) {
                        item(key = "voice_default") {
                            OutlinedButton(
                                onClick = {
                                    ttsVoice = ""
                                    VoxDeckSpeechRouter.setTtsVoice(context, "")
                                    speechStatus = VoxDeckSpeechRouter.describeStatus()
                                    showVoicePicker = false
                                    VoxDeckSpeechRouter.announce("Voice set to engine default")
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Engine Default Voice${if (ttsVoice.isEmpty()) " (Selected)" else ""}")
                            }
                        }
                        items(filteredVoices, key = { it.name }) { voice ->
                            OutlinedButton(
                                onClick = {
                                    ttsVoice = voice.name
                                    VoxDeckSpeechRouter.setTtsVoice(context, voice.name)
                                    speechStatus = VoxDeckSpeechRouter.describeStatus()
                                    showVoicePicker = false
                                    VoxDeckSpeechRouter.announce("Voice set to ${voice.displayLabel}")
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                val suffix = if (voice.name == ttsVoice) " (Selected)" else ""
                                Text("${voice.displayLabel}$suffix")
                            }
                        }
                        if (allVoices.isEmpty()) {
                            item(key = "no_voices") {
                                Text("No voices reported yet. Tap Test Speech first or check your selected TTS engine.")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVoicePicker = false }) { Text("Close") }
            },
        )
    }

    if (showPerGamePicker) {
        var gameSearch by remember { mutableStateOf("") }
        val allEntries = remember(libraryItems, gestureConfig) {
            val byKey = linkedMapOf<String, Pair<String, Boolean>>()
            VoxDeckBuiltInGesturePresets.presetEntries().forEach { info ->
                byKey[info.key] = info.displayName to true
            }
            libraryItems
                .filterNot { it.isRecommended || it.isRecTeaser || it.isRecLoading }
                .forEach { item ->
                    val folder = if (item.gameSource == GameSource.CUSTOM_GAME) {
                        CustomGameScanner.getFolderPathFromAppId(item.appId)
                    } else {
                        null
                    }
                    val key = VoxDeckGestureStore.canonicalGameKey(
                        gameId = item.appId,
                        gameName = item.name,
                        installLocation = folder,
                    ) ?: return@forEach
                    val title = item.name.ifBlank { key }
                    val existing = byKey[key]
                    if (existing == null) {
                        byKey[key] = title to (VoxDeckBuiltInGesturePresets.presetFor(key) != null)
                    }
                }
            gestureConfig.perGameProfiles.keys.forEach { key ->
                if (!byKey.containsKey(key)) {
                    byKey[key] = key to (VoxDeckBuiltInGesturePresets.presetFor(key) != null)
                }
            }
            byKey.entries.map { (key, info) ->
                val (title, hasPreset) = info
                val isCustomized = gestureConfig.perGameProfiles.containsKey(key)
                val badge = when {
                    isCustomized -> "Custom profile"
                    hasPreset -> "Built-in preset"
                    else -> "Uses global profile"
                }
                val rank = when {
                    isCustomized -> 0
                    hasPreset -> 1
                    else -> 2
                }
                PerGameEditorEntry(key = key, title = title, statusBadge = badge, sortRank = rank)
            }.sortedWith(compareBy<PerGameEditorEntry>({ it.sortRank }, { it.title.lowercase() }))
        }
        val filteredEntries = remember(allEntries, gameSearch) {
            val q = gameSearch.trim()
            if (q.isEmpty()) allEntries else allEntries.filter {
                it.title.contains(q, ignoreCase = true) || it.key.contains(q, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showPerGamePicker = false },
            title = { Text("Choose Game to Customize", modifier = Modifier.semantics { heading() }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = gameSearch,
                        onValueChange = { gameSearch = it },
                        label = { Text("Search games (${allEntries.size})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp),
                    ) {
                        items(filteredEntries, key = { it.key }) { entry ->
                            OutlinedButton(
                                onClick = {
                                    showPerGamePicker = false
                                    gestureEditorTarget = entry.key to entry.title
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("${entry.title} — ${entry.statusBadge}")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPerGamePicker = false }) { Text("Close") }
            },
        )
    }

    if (showImportJsonDialog) {
        var jsonInput by remember { mutableStateOf("") }
        var importError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showImportJsonDialog = false },
            title = { Text("Import Gesture Profiles JSON", modifier = Modifier.semantics { heading() }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            jsonInput = clipboard.getText()?.text.orEmpty()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Paste from Clipboard")
                    }
                    OutlinedTextField(
                        value = jsonInput,
                        onValueChange = {
                            jsonInput = it
                            importError = null
                        },
                        label = { Text("Gesture profiles JSON") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    importError?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        VoxDeckGestureStore.importJson(context, jsonInput)
                            .onSuccess { count ->
                                showImportJsonDialog = false
                                settingsNotice = "Imported gesture configuration ($count per-game profile(s))."
                                VoxDeckSpeechRouter.announce(settingsNotice)
                            }
                            .onFailure { err ->
                                importError = "Invalid gesture JSON: ${err.message ?: err.javaClass.simpleName}"
                            }
                    },
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportJsonDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text("Reset All Gesture Profiles?") },
            text = {
                Text("This clears your global gesture overrides and all per-game customizations, restoring VoxDeck defaults and built-in game presets.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResetAll = false
                        VoxDeckGestureStore.resetAll(context)
                        settingsNotice = "Reset all gesture profiles to defaults."
                        VoxDeckSpeechRouter.announce(settingsNotice)
                    },
                ) {
                    Text("Reset All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) { Text("Cancel") }
            },
        )
    }

    gestureEditorTarget?.let { (targetKey, targetTitle) ->
        VoxDeckGestureEditorDialog(
            gameKey = targetKey,
            gameTitle = targetTitle,
            onDismiss = { gestureEditorTarget = null },
            onSaved = {
                settingsNotice = "Saved gesture profile${targetTitle?.let { " for $it" }.orEmpty()}."
            },
        )
    }
}

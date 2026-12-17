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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gamenative.accessibility.input.BuiltInAction
import app.gamenative.accessibility.input.GestureAction
import app.gamenative.accessibility.input.GestureTrigger
import app.gamenative.accessibility.input.GestureTriggerCategory
import app.gamenative.accessibility.input.VoxDeckBuiltInGesturePresets
import app.gamenative.accessibility.input.VoxDeckGestureConfig
import app.gamenative.accessibility.input.VoxDeckGestureProfile
import app.gamenative.accessibility.input.VoxDeckGestureStore
import app.gamenative.accessibility.input.VoxDeckKeyCatalog
import app.gamenative.accessibility.input.VoxDeckPlayPadView
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter

/**
 * Full-screen, screen-reader-first Global & Per-Game Gesture Editor.
 *
 * When [gameKey] is null, edits VoxDeck's global user profile. When non-null,
 * edits per-game overrides layered cleanly on top of the global profile and
 * any built-in game preset.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoxDeckGestureEditorDialog(
    gameKey: String?,
    gameTitle: String? = null,
    onDismiss: () -> Unit,
    onSaved: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val normalizedGameKey = remember(gameKey) { gameKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } }
    val config by VoxDeckGestureStore.configFlow.collectAsStateWithLifecycle()

    var draftProfile by remember(normalizedGameKey) {
        mutableStateOf(
            if (normalizedGameKey == null) {
                config.globalProfile
            } else {
                config.perGameProfiles[normalizedGameKey] ?: VoxDeckGestureProfile()
            },
        )
    }
    var pickerTrigger by remember { mutableStateOf<GestureTrigger?>(null) }
    var statusMessage by remember { mutableStateOf("") }

    val previewConfig: VoxDeckGestureConfig = remember(config, normalizedGameKey, draftProfile) {
        if (normalizedGameKey == null) {
            config.copy(globalProfile = draftProfile)
        } else {
            config.copy(perGameProfiles = config.perGameProfiles + (normalizedGameKey to draftProfile))
        }
    }
    val previewResolved = remember(previewConfig, normalizedGameKey) {
        VoxDeckBuiltInGesturePresets.resolve(previewConfig, normalizedGameKey)
    }
    val baseResolvedWithoutOverride = remember(config, normalizedGameKey) {
        if (normalizedGameKey == null) {
            VoxDeckBuiltInGesturePresets.resolve(VoxDeckGestureConfig(useBuiltInGamePresets = config.useBuiltInGamePresets), null)
        } else {
            VoxDeckBuiltInGesturePresets.resolve(
                config.copy(perGameProfiles = config.perGameProfiles - normalizedGameKey),
                normalizedGameKey,
            )
        }
    }

    val hasPauseMenuGesture = remember(previewResolved) {
        previewResolved.bindings.values.any {
            it is GestureAction.BuiltIn && it.action == BuiltInAction.OPEN_PAUSE_MENU
        }
    }

    val screenTitle = if (normalizedGameKey == null) {
        "Global Gesture Editor"
    } else {
        "Gestures: ${gameTitle?.takeIf { it.isNotBlank() } ?: normalizedGameKey}"
    }

    DisposableEffect(screenTitle) {
        VoxDeckSpeechRouter.announce(screenTitle)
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
                                text = screenTitle,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.semantics { contentDescription = "Cancel gesture editing" },
                            ) {
                                Text("Cancel", modifier = Modifier.clearAndSetSemantics {})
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
                    item(key = "summary") {
                        Text(
                            text = if (normalizedGameKey == null) {
                                "Customize default touch gestures used across all games. Per-game presets or overrides still take priority when enabled."
                            } else {
                                "Active layer: ${previewResolved.sourceLabel}. Tap any gesture to override it just for ${gameTitle ?: normalizedGameKey}."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    if (statusMessage.isNotBlank()) {
                        item(key = "status") {
                            Text(
                                text = statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }

                    if (!hasPauseMenuGesture) {
                        item(key = "menu_warning") {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {},
                            ) {
                                Text(
                                    text = "Warning: No touch gesture is bound to Open VoxDeck Game Menu. You can still use the top bar VoxDeck Menu button or press Shift + Escape.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }

                    item(key = "top_save_reset") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Button(
                                onClick = {
                                    if (normalizedGameKey == null) {
                                        if (draftProfile == VoxDeckGestureProfile()) {
                                            VoxDeckGestureStore.resetGlobalProfile(context)
                                        } else {
                                            VoxDeckGestureStore.saveGlobalProfile(context, draftProfile)
                                        }
                                    } else {
                                        if (draftProfile == VoxDeckGestureProfile()) {
                                            VoxDeckGestureStore.resetGameProfile(context, normalizedGameKey)
                                        } else {
                                            VoxDeckGestureStore.saveGameProfile(context, normalizedGameKey, draftProfile)
                                        }
                                    }
                                    VoxDeckSpeechRouter.announce("Saved gesture profile")
                                    onSaved?.invoke()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Save Profile")
                            }
                            OutlinedButton(
                                onClick = {
                                    draftProfile = VoxDeckGestureProfile()
                                    statusMessage = if (normalizedGameKey == null) {
                                        "Reset draft to VoxDeck factory defaults. Tap Save Profile to apply."
                                    } else {
                                        "Cleared per-game overrides (inheriting ${baseResolvedWithoutOverride.sourceLabel}). Tap Save Profile to apply."
                                    }
                                    VoxDeckSpeechRouter.announce(statusMessage)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (normalizedGameKey == null) "Reset Defaults" else "Reset Game")
                            }
                        }
                    }

                    item(key = "tuning_heading") {
                        Text(
                            text = "Play Pad Mode & Touch Tuning",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .semantics { heading() },
                        )
                    }

                    item(key = "pad_mode_picker") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Play Pad Mode (active: ${previewResolved.padMode.label})",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (normalizedGameKey != null) {
                                    FilterChip(
                                        selected = draftProfile.padModeOverride == null,
                                        onClick = {
                                            draftProfile = draftProfile.copy(padModeOverride = null)
                                            statusMessage = "Play pad mode set to inherit (${baseResolvedWithoutOverride.padMode.label})"
                                        },
                                        label = { Text("Inherit (${baseResolvedWithoutOverride.padMode.label})") },
                                    )
                                }
                                VoxDeckPlayPadView.PadMode.entries.forEach { padMode ->
                                    val selected = if (normalizedGameKey != null) {
                                        draftProfile.padModeOverride == padMode.name
                                    } else {
                                        previewResolved.padMode == padMode
                                    }
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            draftProfile = draftProfile.copy(padModeOverride = padMode.name)
                                            statusMessage = "Play pad mode set to ${padMode.label}"
                                        },
                                        label = { Text(padMode.label) },
                                    )
                                }
                            }
                        }
                    }

                    item(key = "double_tap_picker") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val activeLabel = if (previewResolved.doubleTapWindowMs == 0) {
                                "Off (Zero-delay single tap)"
                            } else {
                                "${previewResolved.doubleTapWindowMs} ms"
                            }
                            Text(
                                text = "Double-Tap Window (active: $activeLabel)",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (normalizedGameKey != null) {
                                    FilterChip(
                                        selected = draftProfile.doubleTapWindowMs == null,
                                        onClick = {
                                            draftProfile = draftProfile.copy(doubleTapWindowMs = null)
                                            statusMessage = "Double-tap window set to inherit"
                                        },
                                        label = { Text("Inherit") },
                                    )
                                }
                                listOf(
                                    0 to "Off (Instant Tap)",
                                    180 to "Fast (180 ms)",
                                    240 to "Default (240 ms)",
                                    360 to "Relaxed (360 ms)",
                                ).forEach { (ms, label) ->
                                    val selected = if (normalizedGameKey != null) {
                                        draftProfile.doubleTapWindowMs == ms
                                    } else {
                                        previewResolved.doubleTapWindowMs == ms
                                    }
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            draftProfile = draftProfile.copy(doubleTapWindowMs = ms)
                                            statusMessage = "Double-tap window set to $label"
                                        },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                    }

                    item(key = "swipe_sensitivity_picker") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Swipe Sensitivity (active: ${previewResolved.swipeThresholdDp} dp)",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (normalizedGameKey != null) {
                                    FilterChip(
                                        selected = draftProfile.swipeThresholdDp == null,
                                        onClick = {
                                            draftProfile = draftProfile.copy(swipeThresholdDp = null)
                                            statusMessage = "Swipe sensitivity set to inherit"
                                        },
                                        label = { Text("Inherit") },
                                    )
                                }
                                listOf(
                                    24 to "High (24 dp)",
                                    36 to "Normal (36 dp)",
                                    50 to "Wide (50 dp)",
                                ).forEach { (dp, label) ->
                                    val selected = if (normalizedGameKey != null) {
                                        draftProfile.swipeThresholdDp == dp
                                    } else {
                                        previewResolved.swipeThresholdDp == dp
                                    }
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            draftProfile = draftProfile.copy(swipeThresholdDp = dp)
                                            statusMessage = "Swipe sensitivity set to $label"
                                        },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                    }

                    item(key = "haptics_picker") {
                        val hapticsStateText = when (draftProfile.hapticsEnabled) {
                            true -> "On (Custom)"
                            false -> "Off (Custom)"
                            null -> if (normalizedGameKey != null) {
                                "Inherit (${if (previewResolved.hapticsEnabled) "On" else "Off"})"
                            } else {
                                if (previewResolved.hapticsEnabled) "On" else "Off"
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val next = if (normalizedGameKey != null) {
                                    when (draftProfile.hapticsEnabled) {
                                        null -> true
                                        true -> false
                                        false -> null
                                    }
                                } else {
                                    !(draftProfile.hapticsEnabled ?: previewResolved.hapticsEnabled)
                                }
                                draftProfile = draftProfile.copy(hapticsEnabled = next)
                                statusMessage = "Gesture vibration haptics updated"
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Gesture Vibration Haptics: $hapticsStateText")
                        }
                    }

                    GestureTriggerCategory.entries.forEach { category ->
                        item(key = "cat_${category.name}") {
                            Text(
                                text = category.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .semantics { heading() },
                            )
                        }
                        val triggersInCategory = GestureTrigger.entries.filter { it.category == category }
                        items(
                            items = triggersInCategory,
                            key = { "trigger_${it.id}" },
                        ) { trigger ->
                            val explicitAction = draftProfile.bindings[trigger]
                            val effectiveAction = previewResolved.actionFor(trigger)
                            val originNote = if (explicitAction != null) {
                                "Custom"
                            } else {
                                "Inherited"
                            }
                            GestureBindingRowCard(
                                trigger = trigger,
                                effectiveAction = effectiveAction,
                                originNote = originNote,
                                onClick = { pickerTrigger = trigger },
                            )
                        }
                    }

                    item(key = "bottom_save") {
                        Spacer(modifier = Modifier.height(6.dp))
                        Button(
                            onClick = {
                                if (normalizedGameKey == null) {
                                    if (draftProfile == VoxDeckGestureProfile()) {
                                        VoxDeckGestureStore.resetGlobalProfile(context)
                                    } else {
                                        VoxDeckGestureStore.saveGlobalProfile(context, draftProfile)
                                    }
                                } else {
                                    if (draftProfile == VoxDeckGestureProfile()) {
                                        VoxDeckGestureStore.resetGameProfile(context, normalizedGameKey)
                                    } else {
                                        VoxDeckGestureStore.saveGameProfile(context, normalizedGameKey, draftProfile)
                                    }
                                }
                                VoxDeckSpeechRouter.announce("Saved gesture profile")
                                onSaved?.invoke()
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Save Gesture Profile")
                        }
                    }
                }
            }
        }
    }

    pickerTrigger?.let { trigger ->
        val explicit = draftProfile.bindings[trigger]
        val currentEffective = previewResolved.actionFor(trigger)
        VoxDeckActionPickerDialog(
            trigger = trigger,
            currentAction = currentEffective,
            hasExplicitOverride = explicit != null,
            inheritedActionLabel = baseResolvedWithoutOverride.actionFor(trigger).displayLabel(),
            onSelectAction = { chosen ->
                draftProfile = draftProfile.copy(
                    bindings = draftProfile.bindings + (trigger to chosen),
                )
                statusMessage = "${trigger.label} set to ${chosen.displayLabel()}"
                VoxDeckSpeechRouter.announce(statusMessage)
                pickerTrigger = null
            },
            onResetToInherited = {
                draftProfile = draftProfile.copy(
                    bindings = draftProfile.bindings - trigger,
                )
                statusMessage = "${trigger.label} reset to inherited (${baseResolvedWithoutOverride.actionFor(trigger).displayLabel()})"
                VoxDeckSpeechRouter.announce(statusMessage)
                pickerTrigger = null
            },
            onDismiss = { pickerTrigger = null },
        )
    }
}

@Composable
private fun GestureBindingRowCard(
    trigger: GestureTrigger,
    effectiveAction: GestureAction,
    originNote: String,
    onClick: () -> Unit,
) {
    val actionLabel = effectiveAction.displayLabel()
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "${trigger.label}, currently $actionLabel, $originNote. Activate to change."
            },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = trigger.label,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "$actionLabel ($originNote)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

private enum class PickerFilter(val label: String) {
    ALL("All"),
    BUILT_IN("VoxDeck Actions"),
    COMMON("Common"),
    LETTERS("A–Z"),
    NUMBERS("0–9"),
    FUNCTION("F1–F12"),
    NAVIGATION("Navigation"),
    NUMPAD_SYMBOLS("Numpad & Symbols"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoxDeckActionPickerDialog(
    trigger: GestureTrigger,
    currentAction: GestureAction,
    hasExplicitOverride: Boolean,
    inheritedActionLabel: String,
    onSelectAction: (GestureAction) -> Unit,
    onResetToInherited: () -> Unit,
    onDismiss: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(PickerFilter.ALL) }
    var useCtrl by remember {
        mutableStateOf((currentAction as? GestureAction.KeyChord)?.modifierNames?.contains("KEY_CTRL_L") == true)
    }
    var useShift by remember {
        mutableStateOf((currentAction as? GestureAction.KeyChord)?.modifierNames?.contains("KEY_SHIFT_L") == true)
    }
    var useAlt by remember {
        mutableStateOf((currentAction as? GestureAction.KeyChord)?.modifierNames?.contains("KEY_ALT_L") == true)
    }
    var holdWhileSwiped by remember {
        mutableStateOf(
            (currentAction as? GestureAction.KeyTap)?.holdWhileSwiped ?: trigger.isHoldable,
        )
    }

    val q = search.trim()
    val showBuiltIns = filter == PickerFilter.ALL || filter == PickerFilter.BUILT_IN
    val filteredBuiltIns = remember(q, showBuiltIns) {
        if (!showBuiltIns) {
            emptyList()
        } else {
            BuiltInAction.entries.filter { act ->
                q.isEmpty() || act.label.contains(q, ignoreCase = true) || act.id.contains(q, ignoreCase = true)
            }
        }
    }
    val filteredKeys = remember(q, filter) {
        val targetCat = when (filter) {
            PickerFilter.ALL, PickerFilter.BUILT_IN -> null
            PickerFilter.COMMON -> VoxDeckKeyCatalog.KeyCategory.COMMON
            PickerFilter.LETTERS -> VoxDeckKeyCatalog.KeyCategory.LETTERS
            PickerFilter.NUMBERS -> VoxDeckKeyCatalog.KeyCategory.NUMBERS
            PickerFilter.FUNCTION -> VoxDeckKeyCatalog.KeyCategory.FUNCTION
            PickerFilter.NAVIGATION -> VoxDeckKeyCatalog.KeyCategory.NAVIGATION
            PickerFilter.NUMPAD_SYMBOLS -> VoxDeckKeyCatalog.KeyCategory.NUMPAD_SYMBOLS
        }
        if (filter == PickerFilter.BUILT_IN) {
            emptyList()
        } else {
            VoxDeckKeyCatalog.allKeys.filter { choice ->
                (targetCat == null || choice.category == targetCat) &&
                    (q.isEmpty() || choice.label.contains(q, ignoreCase = true) || choice.keycodeName.contains(q, ignoreCase = true))
            }
        }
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
                                text = "Assign: ${trigger.label}",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            TextButton(onClick = onDismiss) {
                                Text("Close")
                            }
                        }
                        HorizontalDivider()
                    }
                },
            ) { paddingValues ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = { Text("Search keys or VoxDeck actions") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(PickerFilter.entries) { f ->
                            FilterChip(
                                selected = f == filter,
                                onClick = { filter = f },
                                label = { Text(f.label) },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = useCtrl, onCheckedChange = { useCtrl = it })
                            Text("Ctrl")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = useShift, onCheckedChange = { useShift = it })
                            Text("Shift")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = useAlt, onCheckedChange = { useAlt = it })
                            Text("Alt")
                        }
                        if (trigger.isHoldable && !useCtrl && !useShift && !useAlt) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = holdWhileSwiped, onCheckedChange = { holdWhileSwiped = it })
                                Text("Hold while touched")
                            }
                        }
                    }
                    if (hasExplicitOverride) {
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = onResetToInherited,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Reset to Inherited ($inheritedActionLabel)")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (filteredBuiltIns.isNotEmpty()) {
                            item(key = "hdr_builtin") {
                                Text(
                                    text = "VoxDeck Actions",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.semantics { heading() },
                                )
                            }
                            items(filteredBuiltIns, key = { "act_${it.id}" }) { act ->
                                OutlinedButton(
                                    onClick = { onSelectAction(GestureAction.BuiltIn(act)) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(act.label)
                                }
                            }
                        }
                        if (filteredKeys.isNotEmpty()) {
                            item(key = "hdr_keys") {
                                val modPrefix = buildList {
                                    if (useCtrl) add("Ctrl")
                                    if (useShift) add("Shift")
                                    if (useAlt) add("Alt")
                                }.joinToString(" + ")
                                Text(
                                    text = if (modPrefix.isEmpty()) "Keyboard Keys" else "Keyboard Keys (with $modPrefix +)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .semantics { heading() },
                                )
                            }
                            items(filteredKeys, key = { "key_${it.keycodeName}" }) { choice ->
                                val mods = buildList {
                                    if (useCtrl) add("KEY_CTRL_L")
                                    if (useShift) add("KEY_SHIFT_L")
                                    if (useAlt) add("KEY_ALT_L")
                                }
                                val action = if (mods.isNotEmpty()) {
                                    GestureAction.KeyChord(mods, choice.keycodeName)
                                } else {
                                    GestureAction.KeyTap(choice.keycodeName, holdWhileSwiped = trigger.isHoldable && holdWhileSwiped)
                                }
                                OutlinedButton(
                                    onClick = { onSelectAction(action) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(action.displayLabel())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

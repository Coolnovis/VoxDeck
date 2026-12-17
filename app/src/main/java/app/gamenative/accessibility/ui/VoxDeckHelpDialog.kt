package app.gamenative.accessibility.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gamenative.accessibility.input.GestureTrigger
import app.gamenative.accessibility.input.GestureTriggerCategory
import app.gamenative.accessibility.input.ResolvedGestureProfile
import app.gamenative.accessibility.input.VoxDeckGestureStore
import app.gamenative.accessibility.input.VoxDeckPlayPadView
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter

data class VoxDeckHelpEntry(
    val input: String,
    val action: String,
)

data class VoxDeckHelpSection(
    val title: String,
    val summary: String,
    val entries: List<VoxDeckHelpEntry>,
)

/**
 * Authoritative catalog of VoxDeck's in-game Direct Touch gestures,
 * JRPG Tactile Pad zones, in-game toolbar actions, and keyboard commands.
 */
object VoxDeckHelpContent {

    val sections: List<VoxDeckHelpSection> = listOf(
        VoxDeckHelpSection(
            title = "In-Game Touch Gestures (Audio Game Gesture Pad)",
            summary = "Default mode on the Direct Touch Play Pad below the top bar. Works with SandFly and BackTalk Direct Touch Regions.",
            entries = listOf(
                VoxDeckHelpEntry(
                    input = "1-finger swipe Up, Down, Left, or Right",
                    action = "Presses the matching Arrow key. Swipe and hold to keep holding the arrow until you lift your finger; quick flicks tap the arrow.",
                ),
                VoxDeckHelpEntry(
                    input = "1-finger single tap",
                    action = "Presses Enter.",
                ),
                VoxDeckHelpEntry(
                    input = "1-finger double tap",
                    action = "Presses Space.",
                ),
                VoxDeckHelpEntry(
                    input = "2-finger tap",
                    action = "Presses Escape.",
                ),
                VoxDeckHelpEntry(
                    input = "2-finger swipe Right",
                    action = "Presses Tab.",
                ),
                VoxDeckHelpEntry(
                    input = "2-finger swipe Left",
                    action = "Presses Shift plus Tab.",
                ),
                VoxDeckHelpEntry(
                    input = "2-finger swipe Up",
                    action = "Presses Page Up.",
                ),
                VoxDeckHelpEntry(
                    input = "2-finger swipe Down",
                    action = "Presses Page Down.",
                ),
                VoxDeckHelpEntry(
                    input = "3-finger tap",
                    action = "Repeats the last line spoken by the game.",
                ),
                VoxDeckHelpEntry(
                    input = "3-finger swipe Down",
                    action = "Opens the VoxDeck Game Menu.",
                ),
                VoxDeckHelpEntry(
                    input = "3-finger swipe Up",
                    action = "Opens Type Text to Game so you can enter usernames, chat, or commands with your keyboard or Braille input.",
                ),
            ),
        ),
        VoxDeckHelpSection(
            title = "In-Game Touch Gestures (JRPG Tactile Pad)",
            summary = "Switch to JRPG Tactile Pad inside VoxDeck Game Menu for split-screen multi-touch controls.",
            entries = listOf(
                VoxDeckHelpEntry(
                    input = "Left half: touch and slide",
                    action = "Virtual directional pad (Up, Down, Left, and Right Arrow keys; hold to keep moving).",
                ),
                VoxDeckHelpEntry(
                    input = "Right half, bottom-left",
                    action = "Confirm (Enter).",
                ),
                VoxDeckHelpEntry(
                    input = "Right half, bottom-right",
                    action = "Cancel or Back (Escape).",
                ),
                VoxDeckHelpEntry(
                    input = "Right half, top-left",
                    action = "Menu or next field (Tab).",
                ),
                VoxDeckHelpEntry(
                    input = "Right half, top-right",
                    action = "Action or mod hotkey (Space).",
                ),
            ),
        ),
        VoxDeckHelpSection(
            title = "In-Game Top Bar (Always Explore by Touch)",
            summary = "The top bar stays in normal Explore by Touch so you can always reach VoxDeck controls.",
            entries = listOf(
                VoxDeckHelpEntry(
                    input = "VoxDeck Menu",
                    action = "Switch input mode (Gesture Pad, JRPG Tactile Pad, Accessible Buttons, or Physical Keyboard Only), switch Game Speech Output, open VoxDeck Settings or Gesture Editor, view Speech History, open Help, or Exit Game.",
                ),
                VoxDeckHelpEntry(
                    input = "Type Text",
                    action = "Opens the on-screen text input dialog with auto-focused keyboard, Send, Send Backspace, and a Press Enter after sending option.",
                ),
                VoxDeckHelpEntry(
                    input = "Read Screen",
                    action = "Reads on-screen text aloud using on-device OCR for installers or unvoiced dialogs.",
                ),
                VoxDeckHelpEntry(
                    input = "Repeat Speech",
                    action = "Re-reads the most recent line spoken by the game.",
                ),
            ),
        ),
        VoxDeckHelpSection(
            title = "In-Game Physical Keyboard Commands",
            summary = "Connect a Bluetooth or USB keyboard (or switch to Physical Keyboard Only mode in VoxDeck Game Menu).",
            entries = listOf(
                VoxDeckHelpEntry(
                    input = "Standard keys (letters, numbers, arrows, Enter, Space, Tab, F1 to F12, Ctrl/Alt/Shift combos)",
                    action = "Passed directly to the running Windows or Web game.",
                ),
                VoxDeckHelpEntry(
                    input = "Short Escape press",
                    action = "Sent directly to the game as Escape.",
                ),
                VoxDeckHelpEntry(
                    input = "Shift + Escape (or hold Escape for 2 seconds)",
                    action = "Opens the VoxDeck Game Menu (Resume Game, Input Mode, Speech Output, Gesture Editor, Settings, Help, and Exit Game).",
                ),
                VoxDeckHelpEntry(
                    input = "Escape (while a menu is open or paused)",
                    action = "Closes the open menu and returns to the game, or opens the VoxDeck Game Menu if paused.",
                ),
                VoxDeckHelpEntry(
                    input = "Enter / Send inside Type Text dialog",
                    action = "Sends your typed text into the game immediately.",
                ),
            ),
        ),
        VoxDeckHelpSection(
            title = "VoxDeck App Keyboard & Navigation Commands",
            summary = "Works across My Library, Audiogame Manager, Accessibility Mods, Linux Games, and Stores & Settings.",
            entries = listOf(
                VoxDeckHelpEntry(
                    input = "Tab / Shift + Tab",
                    action = "Move keyboard focus forward or backward through tabs, search fields, filter chips, and action buttons.",
                ),
                VoxDeckHelpEntry(
                    input = "Arrow keys",
                    action = "Move between tabs, filter chips, and list controls.",
                ),
                VoxDeckHelpEntry(
                    input = "Enter or Space",
                    action = "Activate the currently focused tab, filter chip, or button.",
                ),
                VoxDeckHelpEntry(
                    input = "Back key or Escape",
                    action = "Close the current dialog, return from Classic Visual View to VoxDeck Accessible Home, or go back from Downloads and App Settings.",
                ),
                VoxDeckHelpEntry(
                    input = "Classic View / Accessible Home button",
                    action = "Switch between VoxDeck's screen-reader-first shell and GameNative's classic visual view at any time.",
                ),
            ),
        ),
    )

    fun helpEntriesForResolvedGestures(resolved: ResolvedGestureProfile): List<VoxDeckHelpEntry> = buildList {
        when (resolved.padMode) {
            VoxDeckPlayPadView.PadMode.KEYBOARD_ONLY -> {
                add(
                    VoxDeckHelpEntry(
                        input = "Physical Keyboard Only mode active",
                        action = "Touch Play Pad is hidden; use a Bluetooth/USB keyboard or switch modes in VoxDeck Game Menu.",
                    ),
                )
            }
            VoxDeckPlayPadView.PadMode.ACCESSIBLE_BUTTONS -> {
                add(
                    VoxDeckHelpEntry(
                        input = "Accessible Buttons mode active (TalkBack friendly)",
                        action = "Explore by Touch buttons below the top bar send D-Pad arrows and the active game's mapped keys.",
                    ),
                )
                GestureTrigger.entries
                    .filter { !resolved.actionFor(it).isNone && it.category != GestureTriggerCategory.JRPG_PAD }
                    .forEach { trigger ->
                        add(VoxDeckHelpEntry(trigger.label, resolved.actionFor(trigger).displayLabel()))
                    }
            }
            VoxDeckPlayPadView.PadMode.JRPG_TACTILE -> {
                add(
                    VoxDeckHelpEntry(
                        input = "Left half: touch and slide",
                        action = "Virtual D-Pad (Up, Down, Left, Right Arrow keys; hold to move).",
                    ),
                )
                GestureTrigger.entries
                    .filter { it.category == GestureTriggerCategory.JRPG_PAD && !resolved.actionFor(it).isNone }
                    .forEach { trigger ->
                        add(VoxDeckHelpEntry(trigger.label, resolved.actionFor(trigger).displayLabel()))
                    }
            }
            VoxDeckPlayPadView.PadMode.GESTURE -> {
                GestureTrigger.entries
                    .filter { it.category != GestureTriggerCategory.JRPG_PAD }
                    .forEach { trigger ->
                        val action = resolved.actionFor(trigger)
                        if (trigger == GestureTrigger.DOUBLE_TAP_1 && (action.isNone || resolved.doubleTapWindowMs == 0)) {
                            add(
                                VoxDeckHelpEntry(
                                    input = trigger.label,
                                    action = "Disabled (zero-delay single tap active).",
                                ),
                            )
                        } else if (!action.isNone) {
                            add(VoxDeckHelpEntry(trigger.label, action.displayLabel()))
                        }
                    }
            }
        }
    }

    fun sectionsForGame(
        profile: VoxDeckGameControlsProfile,
        resolvedGestures: ResolvedGestureProfile? = null,
    ): List<VoxDeckHelpSection> = buildList {
        add(
            VoxDeckHelpSection(
                title = "${profile.gameTitle} — Keyboard Commands",
                summary = profile.profileSummary,
                entries = profile.keyboardCommands,
            ),
        )
        if (resolvedGestures != null) {
            add(
                VoxDeckHelpSection(
                    title = "${profile.gameTitle} — Swipe & Tap Gestures",
                    summary = "${resolvedGestures.sourceLabel}. Active mode: ${resolvedGestures.padMode.label} (recommended: ${profile.recommendedPadMode}).",
                    entries = helpEntriesForResolvedGestures(resolvedGestures),
                ),
            )
        } else {
            add(
                VoxDeckHelpSection(
                    title = "${profile.gameTitle} — Swipe & Tap Gestures",
                    summary = "Recommended play pad: ${profile.recommendedPadMode}. Active on VoxDeck's Direct Touch Play Pad below the top bar.",
                    entries = profile.activeGestures,
                ),
            )
            if (profile.plannedCustomGestures.isNotEmpty()) {
                add(
                    VoxDeckHelpSection(
                        title = "Built-In Custom Gesture Presets",
                        summary = "Active automatically when Built-In Per-Game Presets are enabled, or customizable in VoxDeck's Gesture Editor.",
                        entries = profile.plannedCustomGestures,
                    ),
                )
            }
        }
        addAll(sections)
    }
}

/**
 * Full-screen, screen-reader-first Help page listing either game-specific controls
 * and gestures (when [gameName] or [gameId] is provided) or VoxDeck's global help.
 */
@Composable
fun VoxDeckHelpDialog(
    onDismiss: () -> Unit,
    gameName: String? = null,
    gameId: String? = null,
    gameSourceLabel: String? = null,
    installLocation: String? = null,
    resolvedGestureProfile: ResolvedGestureProfile? = null,
    onEditGestures: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        VoxDeckGestureStore.init(context)
    }
    val gestureConfig by VoxDeckGestureStore.configFlow.collectAsStateWithLifecycle()

    val hasGameTarget = !gameName.isNullOrBlank() || !gameId.isNullOrBlank()
    val canonicalKey = remember(gameId, gameName, installLocation, hasGameTarget) {
        if (hasGameTarget) {
            VoxDeckGestureStore.canonicalGameKey(
                gameId = gameId,
                gameName = gameName,
                installLocation = installLocation,
            )
        } else {
            null
        }
    }
    val effectiveGestures = resolvedGestureProfile ?: remember(gestureConfig, canonicalKey, hasGameTarget) {
        if (hasGameTarget) {
            VoxDeckGestureStore.resolve(
                gameId = gameId,
                gameName = gameName,
                installLocation = installLocation,
            )
        } else {
            null
        }
    }

    val gameProfile = remember(gameId, gameName, gameSourceLabel, installLocation) {
        if (hasGameTarget) {
            VoxDeckGameControlsCatalog.resolve(
                gameId = gameId,
                gameName = gameName,
                gameSourceLabel = gameSourceLabel,
                installLocation = installLocation,
            )
        } else {
            null
        }
    }
    val sections = remember(gameProfile, effectiveGestures) {
        if (gameProfile != null) {
            VoxDeckHelpContent.sectionsForGame(gameProfile, effectiveGestures)
        } else {
            VoxDeckHelpContent.sections
        }
    }
    val dialogTitle = gameProfile?.let { "${it.gameTitle} — Controls & Help" } ?: "VoxDeck Controls & Help"
    val announceText = gameProfile?.let { "${it.gameTitle} controls and gestures help" }
        ?: "VoxDeck Controls and Gestures Help"

    var showInlineGestureEditor by remember { mutableStateOf(false) }

    DisposableEffect(announceText) {
        VoxDeckSpeechRouter.announce(announceText)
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
                                text = dialogTitle,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.semantics {
                                    contentDescription = "Close help"
                                },
                            ) {
                                Text(
                                    text = "Close",
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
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
                    if (gameProfile != null && (onEditGestures != null || canonicalKey != null)) {
                        item(key = "customize_game_gestures") {
                            Button(
                                onClick = {
                                    if (onEditGestures != null) {
                                        onEditGestures()
                                    } else {
                                        showInlineGestureEditor = true
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics {
                                        contentDescription = "Customize gestures for ${gameProfile.gameTitle}"
                                    },
                            ) {
                                Text(
                                    text = "Customize Gestures for ${gameProfile.gameTitle}",
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }

                    val tip = gameProfile?.tipNote.orEmpty()
                    if (tip.isNotBlank()) {
                        item(key = "game_tip") {
                            VoxDeckHelpEntryCard(
                                entry = VoxDeckHelpEntry(
                                    input = "Setup & Control Tip",
                                    action = tip,
                                ),
                            )
                        }
                    }
                    sections.forEachIndexed { sectionIndex, section ->
                        item(key = "header_${sectionIndex}_${section.title}") {
                            Column(modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)) {
                                Text(
                                    text = section.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = section.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        itemsIndexed(
                            items = section.entries,
                            key = { entryIndex, _ -> "${sectionIndex}_${entryIndex}" },
                        ) { _, entry ->
                            VoxDeckHelpEntryCard(entry = entry)
                        }
                    }
                    item(key = "bottom_close") {
                        Spacer(modifier = Modifier.height(8.dp))
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "Close controls and gestures help" },
                        ) {
                            Text(
                                text = "Close Help",
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
            }
        }
    }

    if (showInlineGestureEditor) {
        VoxDeckGestureEditorDialog(
            gameKey = canonicalKey,
            gameTitle = gameProfile?.gameTitle ?: gameName,
            onDismiss = { showInlineGestureEditor = false },
        )
    }
}

/**
 * Inline screen-reader-friendly Controls & Gestures Help section embedded directly
 * on a game's detail page.
 */
@Composable
fun VoxDeckGameControlsHelpSection(
    gameName: String,
    gameId: String? = null,
    gameSourceLabel: String? = null,
    installLocation: String? = null,
    onOpenFullHelp: () -> Unit,
    onEditGestures: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        VoxDeckGestureStore.init(context)
    }
    val gestureConfig by VoxDeckGestureStore.configFlow.collectAsStateWithLifecycle()

    val profile = remember(gameId, gameName, gameSourceLabel, installLocation) {
        VoxDeckGameControlsCatalog.resolve(
            gameId = gameId,
            gameName = gameName,
            gameSourceLabel = gameSourceLabel,
            installLocation = installLocation,
        )
    }
    val canonicalKey = remember(gameId, gameName, installLocation) {
        VoxDeckGestureStore.canonicalGameKey(
            gameId = gameId,
            gameName = gameName,
            installLocation = installLocation,
        )
    }
    val resolvedGestures = remember(gestureConfig, gameId, gameName, installLocation) {
        VoxDeckGestureStore.resolve(
            gameId = gameId,
            gameName = gameName,
            installLocation = installLocation,
        )
    }
    val gestureEntries = remember(resolvedGestures) {
        VoxDeckHelpContent.helpEntriesForResolvedGestures(resolvedGestures)
    }
    var showInlineEditor by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = "Controls & Gestures Help",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "${profile.profileSummary} Active gesture profile: ${resolvedGestures.sourceLabel}. Recommended play pad: ${profile.recommendedPadMode}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (profile.tipNote.isNotBlank()) {
            VoxDeckHelpEntryCard(
                entry = VoxDeckHelpEntry(
                    input = "Setup & Control Tip",
                    action = profile.tipNote,
                ),
            )
        }
        Text(
            text = "Keyboard Commands",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { heading() },
        )
        profile.keyboardCommands.forEach { entry ->
            VoxDeckHelpEntryCard(entry = entry)
        }
        Text(
            text = "Swipe & Tap Gestures",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { heading() },
        )
        gestureEntries.forEach { entry ->
            VoxDeckHelpEntryCard(entry = entry)
        }
        OutlinedButton(
            onClick = {
                if (onEditGestures != null) {
                    onEditGestures()
                } else {
                    showInlineEditor = true
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .semantics {
                    contentDescription = "Customize gestures for ${profile.gameTitle}"
                },
        ) {
            Text(
                text = "Customize Gestures for ${profile.gameTitle}",
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        OutlinedButton(
            onClick = onOpenFullHelp,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Open full controls and gestures help for ${profile.gameTitle}"
                },
        ) {
            Text(
                text = "Open Full Controls & Gestures Help",
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }

    if (showInlineEditor && canonicalKey != null) {
        VoxDeckGestureEditorDialog(
            gameKey = canonicalKey,
            gameTitle = profile.gameTitle,
            onDismiss = { showInlineEditor = false },
        )
    }
}

@Composable
private fun VoxDeckHelpEntryCard(entry: VoxDeckHelpEntry) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = entry.input,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.action,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

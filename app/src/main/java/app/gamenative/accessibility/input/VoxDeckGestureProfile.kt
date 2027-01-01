package app.gamenative.accessibility.input

import com.winlator.xserver.XKeycode
import org.json.JSONArray
import org.json.JSONObject

enum class GestureTriggerCategory(val label: String) {
    SINGLE_FINGER("Single-Finger Touch & Swipe"),
    TWO_FINGER("Two-Finger Gestures"),
    THREE_FOUR_FINGER("Three & Four-Finger Gestures"),
    JRPG_PAD("JRPG Tactile Pad Right-Half Buttons"),
}

enum class GestureTrigger(
    val id: String,
    val label: String,
    val category: GestureTriggerCategory,
    val isHoldable: Boolean = false,
) {
    SWIPE_1_UP("swipe_1_up", "1-finger swipe Up", GestureTriggerCategory.SINGLE_FINGER, isHoldable = true),
    SWIPE_1_DOWN("swipe_1_down", "1-finger swipe Down", GestureTriggerCategory.SINGLE_FINGER, isHoldable = true),
    SWIPE_1_LEFT("swipe_1_left", "1-finger swipe Left", GestureTriggerCategory.SINGLE_FINGER, isHoldable = true),
    SWIPE_1_RIGHT("swipe_1_right", "1-finger swipe Right", GestureTriggerCategory.SINGLE_FINGER, isHoldable = true),
    TAP_1("tap_1", "1-finger single tap", GestureTriggerCategory.SINGLE_FINGER),
    DOUBLE_TAP_1("double_tap_1", "1-finger double tap", GestureTriggerCategory.SINGLE_FINGER),
    LONG_PRESS_1("long_press_1", "1-finger long press", GestureTriggerCategory.SINGLE_FINGER),

    TAP_2("tap_2", "2-finger tap", GestureTriggerCategory.TWO_FINGER),
    DOUBLE_TAP_2("double_tap_2", "2-finger double tap", GestureTriggerCategory.TWO_FINGER),
    SWIPE_2_UP("swipe_2_up", "2-finger swipe Up", GestureTriggerCategory.TWO_FINGER),
    SWIPE_2_DOWN("swipe_2_down", "2-finger swipe Down", GestureTriggerCategory.TWO_FINGER),
    SWIPE_2_LEFT("swipe_2_left", "2-finger swipe Left", GestureTriggerCategory.TWO_FINGER),
    SWIPE_2_RIGHT("swipe_2_right", "2-finger swipe Right", GestureTriggerCategory.TWO_FINGER),

    TAP_3("tap_3", "3-finger tap", GestureTriggerCategory.THREE_FOUR_FINGER),
    DOUBLE_TAP_3("double_tap_3", "3-finger double tap", GestureTriggerCategory.THREE_FOUR_FINGER),
    SWIPE_3_UP("swipe_3_up", "3-finger swipe Up", GestureTriggerCategory.THREE_FOUR_FINGER),
    SWIPE_3_DOWN("swipe_3_down", "3-finger swipe Down", GestureTriggerCategory.THREE_FOUR_FINGER),
    SWIPE_3_LEFT("swipe_3_left", "3-finger swipe Left", GestureTriggerCategory.THREE_FOUR_FINGER),
    SWIPE_3_RIGHT("swipe_3_right", "3-finger swipe Right", GestureTriggerCategory.THREE_FOUR_FINGER),
    TAP_4("tap_4", "4-finger tap", GestureTriggerCategory.THREE_FOUR_FINGER),

    JRPG_BOTTOM_LEFT("jrpg_bottom_left", "JRPG Right Half, Bottom-Left", GestureTriggerCategory.JRPG_PAD, isHoldable = true),
    JRPG_BOTTOM_RIGHT("jrpg_bottom_right", "JRPG Right Half, Bottom-Right", GestureTriggerCategory.JRPG_PAD, isHoldable = true),
    JRPG_TOP_LEFT("jrpg_top_left", "JRPG Right Half, Top-Left", GestureTriggerCategory.JRPG_PAD, isHoldable = true),
    JRPG_TOP_RIGHT("jrpg_top_right", "JRPG Right Half, Top-Right", GestureTriggerCategory.JRPG_PAD, isHoldable = true),
    ;

    companion object {
        fun fromId(id: String): GestureTrigger? =
            entries.firstOrNull { it.id == id } ?: entries.firstOrNull { it.name == id }
    }
}

enum class BuiltInAction(val id: String, val label: String) {
    NONE("none", "Unbound (None)"),
    REPEAT_SPEECH("repeat_speech", "Repeat Last Speech"),
    OPEN_PAUSE_MENU("open_pause_menu", "Open VoxDeck Game Menu"),
    OPEN_TEXT_ENTRY("open_text_entry", "Open Type Text Dialog"),
    READ_SCREEN_TEXT("read_screen_text", "Read Screen Text (OCR)"),
    OPEN_SPEECH_HISTORY("open_speech_history", "Open Speech History"),
    CYCLE_PAD_MODE("cycle_pad_mode", "Cycle Play Pad Mode"),
    ;

    companion object {
        fun fromId(id: String): BuiltInAction? =
            entries.firstOrNull { it.id == id } ?: entries.firstOrNull { it.name == id }
    }
}

sealed interface GestureAction {
    data class KeyTap(
        val keycodeName: String,
        val holdWhileSwiped: Boolean = false,
    ) : GestureAction

    data class KeyChord(
        val modifierNames: List<String>,
        val keycodeName: String,
    ) : GestureAction

    data class BuiltIn(
        val action: BuiltInAction,
    ) : GestureAction

    fun displayLabel(): String = when (this) {
        is BuiltIn -> action.label
        is KeyTap -> {
            val base = VoxDeckKeyCatalog.labelFor(keycodeName)
            if (holdWhileSwiped) "$base (hold)" else base
        }
        is KeyChord -> {
            val mods = modifierNames.joinToString(" + ") { VoxDeckKeyCatalog.shortModifierLabel(it) }
            val key = VoxDeckKeyCatalog.labelFor(keycodeName)
            if (mods.isEmpty()) key else "$mods + $key"
        }
    }

    val isNone: Boolean
        get() = this is BuiltIn && action == BuiltInAction.NONE

    companion object {
        fun resolveXKeycode(name: String): XKeycode? =
            runCatching { XKeycode.valueOf(name) }.getOrNull()
    }
}

object VoxDeckKeyCatalog {

    enum class KeyCategory(val label: String) {
        COMMON("Common"),
        LETTERS("A–Z"),
        NUMBERS("0–9"),
        FUNCTION("F1–F12"),
        NAVIGATION("Navigation"),
        NUMPAD_SYMBOLS("Numpad & Symbols"),
    }

    data class KeyChoice(
        val keycodeName: String,
        val label: String,
        val category: KeyCategory,
    )

    val modifiers: List<KeyChoice> = listOf(
        KeyChoice("KEY_CTRL_L", "Ctrl", KeyCategory.COMMON),
        KeyChoice("KEY_SHIFT_L", "Shift", KeyCategory.COMMON),
        KeyChoice("KEY_ALT_L", "Alt", KeyCategory.COMMON),
        KeyChoice("KEY_SHIFT_R", "Right Shift", KeyCategory.COMMON),
        KeyChoice("KEY_CTRL_R", "Right Ctrl", KeyCategory.COMMON),
        KeyChoice("KEY_ALT_R", "Right Alt", KeyCategory.COMMON),
    )

    val allKeys: List<KeyChoice> = buildList {
        addAll(
            listOf(
                KeyChoice("KEY_ENTER", "Enter", KeyCategory.COMMON),
                KeyChoice("KEY_SPACE", "Space", KeyCategory.COMMON),
                KeyChoice("KEY_ESC", "Escape", KeyCategory.COMMON),
                KeyChoice("KEY_TAB", "Tab", KeyCategory.COMMON),
                KeyChoice("KEY_BKSP", "Backspace", KeyCategory.COMMON),
                KeyChoice("KEY_UP", "Up Arrow", KeyCategory.COMMON),
                KeyChoice("KEY_DOWN", "Down Arrow", KeyCategory.COMMON),
                KeyChoice("KEY_LEFT", "Left Arrow", KeyCategory.COMMON),
                KeyChoice("KEY_RIGHT", "Right Arrow", KeyCategory.COMMON),
                KeyChoice("KEY_PRIOR", "Page Up", KeyCategory.COMMON),
                KeyChoice("KEY_NEXT", "Page Down", KeyCategory.COMMON),
                KeyChoice("KEY_SHIFT_L", "Left Shift", KeyCategory.COMMON),
                KeyChoice("KEY_SHIFT_R", "Right Shift", KeyCategory.COMMON),
                KeyChoice("KEY_CTRL_L", "Left Ctrl", KeyCategory.COMMON),
                KeyChoice("KEY_CTRL_R", "Right Ctrl", KeyCategory.COMMON),
                KeyChoice("KEY_ALT_L", "Left Alt", KeyCategory.COMMON),
                KeyChoice("KEY_ALT_R", "Right Alt", KeyCategory.COMMON),
            ),
        )
        for (ch in 'A'..'Z') {
            add(KeyChoice("KEY_$ch", "$ch key", KeyCategory.LETTERS))
        }
        for (digit in '0'..'9') {
            add(KeyChoice("KEY_$digit", "Number $digit", KeyCategory.NUMBERS))
        }
        for (fn in 1..12) {
            add(KeyChoice("KEY_F$fn", "F$fn", KeyCategory.FUNCTION))
        }
        addAll(
            listOf(
                KeyChoice("KEY_HOME", "Home", KeyCategory.NAVIGATION),
                KeyChoice("KEY_END", "End", KeyCategory.NAVIGATION),
                KeyChoice("KEY_INSERT", "Insert", KeyCategory.NAVIGATION),
                KeyChoice("KEY_DEL", "Delete", KeyCategory.NAVIGATION),
                KeyChoice("KEY_PRTSCN", "Print Screen", KeyCategory.NAVIGATION),
                KeyChoice("KEY_CAPS_LOCK", "Caps Lock", KeyCategory.NAVIGATION),
                KeyChoice("KEY_NUM_LOCK", "Num Lock", KeyCategory.NAVIGATION),
                KeyChoice("KEY_SCROLL_LOCK", "Scroll Lock", KeyCategory.NAVIGATION),
            ),
        )
        addAll(
            listOf(
                KeyChoice("KEY_KP_0", "Numpad 0", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_1", "Numpad 1", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_2", "Numpad 2", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_3", "Numpad 3", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_4", "Numpad 4", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_5", "Numpad 5", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_6", "Numpad 6", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_7", "Numpad 7", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_8", "Numpad 8", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_9", "Numpad 9", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_ENTER", "Numpad Enter", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_ADD", "Numpad +", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_SUBTRACT", "Numpad -", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_MULTIPLY", "Numpad *", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_DIVIDE", "Numpad /", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_KP_DEL", "Numpad Decimal / Del", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_MINUS", "Minus (-)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_EQUAL", "Equals (=)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_BRACKET_LEFT", "Left Bracket ([)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_BRACKET_RIGHT", "Right Bracket (])", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_BACKSLASH", "Backslash (\\)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_SEMICOLON", "Semicolon (;)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_APOSTROPHE", "Apostrophe (')", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_GRAVE", "Grave / Backtick (`)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_COMMA", "Comma (,)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_PERIOD", "Period (.)", KeyCategory.NUMPAD_SYMBOLS),
                KeyChoice("KEY_SLASH", "Slash (/)", KeyCategory.NUMPAD_SYMBOLS),
            ),
        )
    }

    private val labelsByCode: Map<String, String> = allKeys.associate { it.keycodeName to it.label }

    fun labelFor(keycodeName: String): String =
        labelsByCode[keycodeName] ?: keycodeName.removePrefix("KEY_")

    fun shortModifierLabel(keycodeName: String): String = when (keycodeName) {
        "KEY_CTRL_L" -> "Ctrl"
        "KEY_CTRL_R" -> "Right Ctrl"
        "KEY_SHIFT_L" -> "Shift"
        "KEY_SHIFT_R" -> "Right Shift"
        "KEY_ALT_L" -> "Alt"
        "KEY_ALT_R" -> "Right Alt"
        else -> labelFor(keycodeName)
    }
}

data class VoxDeckGestureProfile(
    val padModeOverride: String? = null,
    val swipeThresholdDp: Int? = null,
    val doubleTapWindowMs: Int? = null,
    val hapticsEnabled: Boolean? = null,
    val bindings: Map<GestureTrigger, GestureAction> = emptyMap(),
)

data class VoxDeckGestureConfig(
    val version: Int = CURRENT_VERSION,
    val useBuiltInGamePresets: Boolean = true,
    val globalProfile: VoxDeckGestureProfile = VoxDeckGestureProfile(),
    val perGameProfiles: Map<String, VoxDeckGestureProfile> = emptyMap(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

data class ResolvedGestureProfile(
    val gameKey: String?,
    val sourceLabel: String,
    val hasCustomGameOverride: Boolean,
    val hasBuiltInPreset: Boolean,
    val padMode: VoxDeckPlayPadView.PadMode,
    val swipeThresholdDp: Int,
    val doubleTapWindowMs: Int,
    val hapticsEnabled: Boolean,
    val bindings: Map<GestureTrigger, GestureAction>,
) {
    fun actionFor(trigger: GestureTrigger): GestureAction =
        bindings[trigger] ?: GestureAction.BuiltIn(BuiltInAction.NONE)
}

object VoxDeckBuiltInGesturePresets {

    const val DEFAULT_SWIPE_THRESHOLD_DP = 36
    const val DEFAULT_DOUBLE_TAP_WINDOW_MS = 240

    val factoryDefault: VoxDeckGestureProfile = VoxDeckGestureProfile(
        padModeOverride = VoxDeckPlayPadView.PadMode.GESTURE.name,
        swipeThresholdDp = DEFAULT_SWIPE_THRESHOLD_DP,
        doubleTapWindowMs = DEFAULT_DOUBLE_TAP_WINDOW_MS,
        hapticsEnabled = true,
        bindings = mapOf(
            GestureTrigger.SWIPE_1_UP to GestureAction.KeyTap("KEY_UP", holdWhileSwiped = true),
            GestureTrigger.SWIPE_1_DOWN to GestureAction.KeyTap("KEY_DOWN", holdWhileSwiped = true),
            GestureTrigger.SWIPE_1_LEFT to GestureAction.KeyTap("KEY_LEFT", holdWhileSwiped = true),
            GestureTrigger.SWIPE_1_RIGHT to GestureAction.KeyTap("KEY_RIGHT", holdWhileSwiped = true),
            GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_ENTER"),
            GestureTrigger.DOUBLE_TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.BuiltIn(BuiltInAction.NONE),
            GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ESC"),
            GestureTrigger.DOUBLE_TAP_2 to GestureAction.BuiltIn(BuiltInAction.NONE),
            GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_TAB"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyChord(listOf("KEY_SHIFT_L"), "KEY_TAB"),
            GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_PRIOR"),
            GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_NEXT"),
            GestureTrigger.TAP_3 to GestureAction.BuiltIn(BuiltInAction.REPEAT_SPEECH),
            GestureTrigger.DOUBLE_TAP_3 to GestureAction.BuiltIn(BuiltInAction.NONE),
            GestureTrigger.SWIPE_3_DOWN to GestureAction.BuiltIn(BuiltInAction.OPEN_PAUSE_MENU),
            GestureTrigger.SWIPE_3_UP to GestureAction.BuiltIn(BuiltInAction.OPEN_TEXT_ENTRY),
            GestureTrigger.SWIPE_3_LEFT to GestureAction.BuiltIn(BuiltInAction.READ_SCREEN_TEXT),
            GestureTrigger.SWIPE_3_RIGHT to GestureAction.BuiltIn(BuiltInAction.OPEN_SPEECH_HISTORY),
            GestureTrigger.TAP_4 to GestureAction.BuiltIn(BuiltInAction.CYCLE_PAD_MODE),
            GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_ENTER", holdWhileSwiped = true),
            GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_ESC", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_TAB", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_SPACE", holdWhileSwiped = true),
        ),
    )

    private val jvpaRpgProfile = VoxDeckGestureProfile(
        padModeOverride = VoxDeckPlayPadView.PadMode.JRPG_TACTILE.name,
        bindings = mapOf(
            GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_X", holdWhileSwiped = true),
            GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_Z", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_ENTER", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_A", holdWhileSwiped = true),
            GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_X"),
            GestureTrigger.DOUBLE_TAP_1 to GestureAction.KeyTap("KEY_Z"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
            GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ENTER"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_Q"),
            GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_W"),
        ),
    )

    private val jvpaActionProfile = VoxDeckGestureProfile(
        padModeOverride = VoxDeckPlayPadView.PadMode.JRPG_TACTILE.name,
        bindings = mapOf(
            GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_X", holdWhileSwiped = true),
            GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_Z", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_A", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_S", holdWhileSwiped = true),
            GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_X"),
            GestureTrigger.DOUBLE_TAP_1 to GestureAction.KeyTap("KEY_Z"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ENTER"),
            GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_A"),
            GestureTrigger.DOUBLE_TAP_2 to GestureAction.KeyTap("KEY_S"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_Q"),
            GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_W"),
        ),
    )

    private val manamonProfile = VoxDeckGestureProfile(
        bindings = mapOf(
            GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_M"),
            GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_S"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_I"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_SPACE"),
        ),
    )

    private val swampProfile = VoxDeckGestureProfile(
        bindings = mapOf(
            GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
            GestureTrigger.DOUBLE_TAP_1 to GestureAction.KeyTap("KEY_R"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
            GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_F"),
            GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_1"),
            GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_2"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_Q"),
            GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_E"),
        ),
    )

    private val racingProfile = VoxDeckGestureProfile(
        bindings = mapOf(
            GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
            GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_ENTER"),
        ),
    )

    private val rpgProfile = VoxDeckGestureProfile(
        bindings = mapOf(
            GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_C"),
            GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_I"),
            GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
        ),
    )

    private val pixelRemasterProfile = VoxDeckGestureProfile(
        padModeOverride = VoxDeckPlayPadView.PadMode.JRPG_TACTILE.name,
        bindings = mapOf(
            GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_ENTER", holdWhileSwiped = true),
            GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_BKSP", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_M", holdWhileSwiped = true),
            GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_SPACE", holdWhileSwiped = true),
            GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_BKSP"),
            GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_Q"),
            GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_E"),
        ),
    )

    data class PresetInfo(
        val key: String,
        val displayName: String,
        val profile: VoxDeckGestureProfile,
    )

    private val presetsList: List<PresetInfo> = listOf(
        PresetInfo(
            key = "crazy-party",
            displayName = "Crazy Party",
            profile = VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_F"),
                    GestureTrigger.TAP_3 to GestureAction.KeyTap("KEY_R"),
                    GestureTrigger.DOUBLE_TAP_3 to GestureAction.BuiltIn(BuiltInAction.REPEAT_SPEECH),
                    GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyTap("KEY_1"),
                    GestureTrigger.SWIPE_2_RIGHT to GestureAction.KeyTap("KEY_2"),
                    GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_3"),
                    GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_4"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "audiodisc",
            displayName = "AudioDisc",
            profile = VoxDeckGestureProfile(
                doubleTapWindowMs = 0,
                bindings = mapOf(
                    GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
                    GestureTrigger.DOUBLE_TAP_1 to GestureAction.BuiltIn(BuiltInAction.NONE),
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ENTER"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo("manamon", "Manamon", manamonProfile),
        PresetInfo("manamon-2", "Manamon 2", manamonProfile),
        PresetInfo("swamp", "Swamp", swampProfile),
        PresetInfo("swamp2", "Swamp 2", swampProfile),
        PresetInfo(
            key = "rhythm-rage",
            displayName = "Rhythm Rage",
            profile = VoxDeckGestureProfile(
                swipeThresholdDp = 28,
                doubleTapWindowMs = 0,
                bindings = mapOf(
                    GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
                    GestureTrigger.DOUBLE_TAP_1 to GestureAction.BuiltIn(BuiltInAction.NONE),
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ENTER"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "bop-it-emulator",
            displayName = "Bop It Emulator",
            profile = VoxDeckGestureProfile(
                doubleTapWindowMs = 0,
                bindings = mapOf(
                    GestureTrigger.SWIPE_1_UP to GestureAction.KeyTap("KEY_W", holdWhileSwiped = false),
                    GestureTrigger.SWIPE_1_DOWN to GestureAction.KeyTap("KEY_S", holdWhileSwiped = false),
                    GestureTrigger.SWIPE_1_LEFT to GestureAction.KeyTap("KEY_A", holdWhileSwiped = false),
                    GestureTrigger.SWIPE_1_RIGHT to GestureAction.KeyTap("KEY_D", holdWhileSwiped = false),
                    GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
                    GestureTrigger.DOUBLE_TAP_1 to GestureAction.BuiltIn(BuiltInAction.NONE),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "executioner-s-rage",
            displayName = "Executioner's Rage",
            profile = VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ENTER"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "bloodshed",
            displayName = "Bloodshed",
            profile = VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.TAP_1 to GestureAction.KeyTap("KEY_SPACE"),
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_ENTER"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo("top-speed-2", "Top Speed 2", racingProfile),
        PresetInfo("top-speed-3", "Top Speed 3", racingProfile),
        PresetInfo("light-cars", "Light Cars", racingProfile),
        PresetInfo("a-hero-s-call", "A Hero's Call", rpgProfile),
        PresetInfo("shadow-line", "Shadow Line", rpgProfile),
        PresetInfo("fireemblem", "Fire Emblem: The Sacred Stones (JVPA)", jvpaRpgProfile),
        PresetInfo("pokemon", "Pokemon Collection (JVPA)", jvpaRpgProfile),
        PresetInfo("ffcollection", "Final Fantasy Collection (JVPA)", jvpaRpgProfile),
        PresetInfo("monkey", "Monkey Island Collection (JVPA)", jvpaRpgProfile),
        PresetInfo("sor", "Streets of Rage Collection (JVPA)", jvpaActionProfile),
        PresetInfo("sor1", "Streets of Rage (JVPA)", jvpaActionProfile),
        PresetInfo("sor2", "Streets of Rage 2 (JVPA)", jvpaActionProfile),
        PresetInfo("brucelee", "Dragon: The Bruce Lee Story (JVPA)", jvpaActionProfile),
        PresetInfo("sf2turbo", "Street Fighter II Turbo (JVPA)", jvpaActionProfile),
        PresetInfo("dragonball", "Dragon Ball Collection (JVPA)", jvpaActionProfile),
        PresetInfo("tekken", "Tekken Collection (JVPA)", jvpaActionProfile),
        PresetInfo("r2r", "Ready 2 Rumble (JVPA)", jvpaActionProfile),
        PresetInfo("digimon", "Digimon Collection (JVPA)", jvpaActionProfile),
        PresetInfo(
            key = "slay-the-spire-say-the-spire",
            displayName = "Slay the Spire (Say the Spire)",
            profile = VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_M"),
                    GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_D"),
                    GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_E"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "stardew-valley-access",
            displayName = "Stardew Valley (Stardew Access)",
            profile = VoxDeckGestureProfile(
                padModeOverride = VoxDeckPlayPadView.PadMode.JRPG_TACTILE.name,
                bindings = mapOf(
                    GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_C", holdWhileSwiped = true),
                    GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_E", holdWhileSwiped = true),
                    GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_X", holdWhileSwiped = true),
                    GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_SPACE", holdWhileSwiped = true),
                ),
            ),
        ),
        PresetInfo(
            key = "balatro-blindfold",
            displayName = "Balatro (Blindfold Mod)",
            profile = VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_PRIOR"),
                    GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_NEXT"),
                    GestureTrigger.LONG_PRESS_1 to GestureAction.KeyTap("KEY_ESC"),
                ),
            ),
        ),
        PresetInfo(
            key = "persona-4-golden-access",
            displayName = "Persona 4 Golden (Accessibility Mod)",
            profile = VoxDeckGestureProfile(
                padModeOverride = VoxDeckPlayPadView.PadMode.JRPG_TACTILE.name,
                bindings = mapOf(
                    GestureTrigger.JRPG_BOTTOM_LEFT to GestureAction.KeyTap("KEY_ENTER", holdWhileSwiped = true),
                    GestureTrigger.JRPG_BOTTOM_RIGHT to GestureAction.KeyTap("KEY_ESC", holdWhileSwiped = true),
                    GestureTrigger.JRPG_TOP_LEFT to GestureAction.KeyTap("KEY_I", holdWhileSwiped = true),
                    GestureTrigger.JRPG_TOP_RIGHT to GestureAction.KeyTap("KEY_SPACE", holdWhileSwiped = true),
                ),
            ),
        ),
        PresetInfo("ff1-pixel-remaster-sr", "Final Fantasy Pixel Remaster", pixelRemasterProfile),
        PresetInfo("ff2-pixel-remaster-sr", "Final Fantasy II Pixel Remaster", pixelRemasterProfile),
        PresetInfo("ff3-pixel-remaster-sr", "Final Fantasy III Pixel Remaster", pixelRemasterProfile),
        PresetInfo("ff4-pixel-remaster-sr", "Final Fantasy IV Pixel Remaster", pixelRemasterProfile),
        PresetInfo("ff5-pixel-remaster-sr", "Final Fantasy V Pixel Remaster", pixelRemasterProfile),
        PresetInfo("ff6-pixel-remaster-sr", "Final Fantasy VI Pixel Remaster", pixelRemasterProfile),
    )

    private val presetsByKey: Map<String, PresetInfo> = presetsList.associateBy { it.key }

    fun presetFor(canonicalGameKey: String?): VoxDeckGestureProfile? {
        if (canonicalGameKey.isNullOrBlank()) return null
        val direct = presetsByKey[canonicalGameKey.lowercase()]?.profile
        if (direct != null) return direct
        if (canonicalGameKey.lowercase().startsWith("bg-")) {
            return VoxDeckGestureProfile(
                bindings = mapOf(
                    GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_S"),
                    GestureTrigger.SWIPE_2_DOWN to GestureAction.KeyTap("KEY_R"),
                ),
            )
        }
        return null
    }

    fun presetEntries(): List<PresetInfo> = presetsList

    fun defaultResolved(): ResolvedGestureProfile = resolve(
        config = VoxDeckGestureConfig(),
        canonicalGameKey = null,
    )

    fun resolve(
        config: VoxDeckGestureConfig,
        canonicalGameKey: String?,
    ): ResolvedGestureProfile {
        val normalizedKey = canonicalGameKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val builtInPreset = if (config.useBuiltInGamePresets) presetFor(normalizedKey) else null
        val customOverride = normalizedKey?.let { config.perGameProfiles[it] }

        val mergedBindings = factoryDefault.bindings.toMutableMap()
        mergedBindings.putAll(config.globalProfile.bindings)
        builtInPreset?.bindings?.let { mergedBindings.putAll(it) }
        customOverride?.bindings?.let { mergedBindings.putAll(it) }

        val rawPadMode = customOverride?.padModeOverride
            ?: builtInPreset?.padModeOverride
            ?: config.globalProfile.padModeOverride
            ?: factoryDefault.padModeOverride
        val padMode = VoxDeckPlayPadView.PadMode.fromName(rawPadMode)

        val swipeThresholdDp = (
            customOverride?.swipeThresholdDp
                ?: builtInPreset?.swipeThresholdDp
                ?: config.globalProfile.swipeThresholdDp
                ?: factoryDefault.swipeThresholdDp
                ?: DEFAULT_SWIPE_THRESHOLD_DP
            ).coerceIn(18, 90)

        val doubleTapWindowMs = (
            customOverride?.doubleTapWindowMs
                ?: builtInPreset?.doubleTapWindowMs
                ?: config.globalProfile.doubleTapWindowMs
                ?: factoryDefault.doubleTapWindowMs
                ?: DEFAULT_DOUBLE_TAP_WINDOW_MS
            ).coerceIn(0, 600)

        val hapticsEnabled = customOverride?.hapticsEnabled
            ?: builtInPreset?.hapticsEnabled
            ?: config.globalProfile.hapticsEnabled
            ?: factoryDefault.hapticsEnabled
            ?: true

        val sourceLabel = when {
            customOverride != null -> "Custom per-game profile"
            builtInPreset != null -> "Built-in preset (${presetsByKey[normalizedKey]?.displayName ?: normalizedKey})"
            config.globalProfile != VoxDeckGestureProfile() -> "Custom global profile"
            else -> "VoxDeck default profile"
        }

        return ResolvedGestureProfile(
            gameKey = normalizedKey,
            sourceLabel = sourceLabel,
            hasCustomGameOverride = customOverride != null,
            hasBuiltInPreset = builtInPreset != null,
            padMode = padMode,
            swipeThresholdDp = swipeThresholdDp,
            doubleTapWindowMs = doubleTapWindowMs,
            hapticsEnabled = hapticsEnabled,
            bindings = mergedBindings,
        )
    }
}

object VoxDeckGestureConfigCodec {

    fun toJson(config: VoxDeckGestureConfig): String {
        val root = JSONObject()
        root.put("version", config.version)
        root.put("useBuiltInGamePresets", config.useBuiltInGamePresets)
        root.put("globalProfile", encodeProfile(config.globalProfile))
        val perGameJson = JSONObject()
        config.perGameProfiles.toSortedMap().forEach { (key, profile) ->
            perGameJson.put(key, encodeProfile(profile))
        }
        root.put("perGameProfiles", perGameJson)
        return root.toString(2)
    }

    fun fromJson(raw: String): VoxDeckGestureConfig {
        val root = JSONObject(raw)
        val version = root.optInt("version", VoxDeckGestureConfig.CURRENT_VERSION)
        val usePresets = root.optBoolean("useBuiltInGamePresets", true)
        val global = root.optJSONObject("globalProfile")?.let(::decodeProfile) ?: VoxDeckGestureProfile()
        val perGame = mutableMapOf<String, VoxDeckGestureProfile>()
        val perGameObj = root.optJSONObject("perGameProfiles")
        if (perGameObj != null) {
            val keys = perGameObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val normalized = key.trim().lowercase()
                if (normalized.isNotEmpty()) {
                    perGameObj.optJSONObject(key)?.let { obj ->
                        perGame[normalized] = decodeProfile(obj)
                    }
                }
            }
        }
        return VoxDeckGestureConfig(
            version = version,
            useBuiltInGamePresets = usePresets,
            globalProfile = global,
            perGameProfiles = perGame,
        )
    }

    private fun encodeProfile(profile: VoxDeckGestureProfile): JSONObject {
        val obj = JSONObject()
        profile.padModeOverride?.let { obj.put("padMode", it) }
        profile.swipeThresholdDp?.let { obj.put("swipeThresholdDp", it) }
        profile.doubleTapWindowMs?.let { obj.put("doubleTapWindowMs", it) }
        profile.hapticsEnabled?.let { obj.put("hapticsEnabled", it) }
        if (profile.bindings.isNotEmpty()) {
            val bindingsObj = JSONObject()
            profile.bindings.forEach { (trigger, action) ->
                bindingsObj.put(trigger.id, encodeAction(action))
            }
            obj.put("bindings", bindingsObj)
        }
        return obj
    }

    private fun decodeProfile(obj: JSONObject): VoxDeckGestureProfile {
        val padMode = if (obj.has("padMode") && !obj.isNull("padMode")) {
            VoxDeckPlayPadView.PadMode.fromNameOrNull(obj.optString("padMode"))?.name
        } else {
            null
        }
        val swipeThresholdDp = if (obj.has("swipeThresholdDp") && !obj.isNull("swipeThresholdDp")) {
            obj.optInt("swipeThresholdDp").coerceIn(18, 90)
        } else {
            null
        }
        val doubleTapWindowMs = if (obj.has("doubleTapWindowMs") && !obj.isNull("doubleTapWindowMs")) {
            obj.optInt("doubleTapWindowMs").coerceIn(0, 600)
        } else {
            null
        }
        val hapticsEnabled = if (obj.has("hapticsEnabled") && !obj.isNull("hapticsEnabled")) {
            obj.optBoolean("hapticsEnabled")
        } else {
            null
        }
        val bindings = mutableMapOf<GestureTrigger, GestureAction>()
        val bindingsObj = obj.optJSONObject("bindings")
        if (bindingsObj != null) {
            val keys = bindingsObj.keys()
            while (keys.hasNext()) {
                val triggerKey = keys.next()
                val trigger = GestureTrigger.fromId(triggerKey) ?: continue
                val actionObj = bindingsObj.optJSONObject(triggerKey) ?: continue
                decodeAction(actionObj)?.let { bindings[trigger] = it }
            }
        }
        return VoxDeckGestureProfile(
            padModeOverride = padMode,
            swipeThresholdDp = swipeThresholdDp,
            doubleTapWindowMs = doubleTapWindowMs,
            hapticsEnabled = hapticsEnabled,
            bindings = bindings,
        )
    }

    private fun encodeAction(action: GestureAction): JSONObject {
        val obj = JSONObject()
        when (action) {
            is GestureAction.BuiltIn -> {
                obj.put("type", "builtin")
                obj.put("id", action.action.id)
            }
            is GestureAction.KeyTap -> {
                obj.put("type", "key")
                obj.put("key", action.keycodeName)
                if (action.holdWhileSwiped) {
                    obj.put("hold", true)
                }
            }
            is GestureAction.KeyChord -> {
                obj.put("type", "chord")
                obj.put("mods", JSONArray(action.modifierNames))
                obj.put("key", action.keycodeName)
            }
        }
        return obj
    }

    private fun decodeAction(obj: JSONObject): GestureAction? {
        return when (obj.optString("type")) {
            "builtin" -> {
                val action = BuiltInAction.fromId(obj.optString("id")) ?: return null
                GestureAction.BuiltIn(action)
            }
            "key" -> {
                val key = obj.optString("key")
                if (GestureAction.resolveXKeycode(key) == null) return null
                GestureAction.KeyTap(
                    keycodeName = key,
                    holdWhileSwiped = obj.optBoolean("hold", false),
                )
            }
            "chord" -> {
                val key = obj.optString("key")
                if (GestureAction.resolveXKeycode(key) == null) return null
                val modsArray = obj.optJSONArray("mods")
                val mods = mutableListOf<String>()
                if (modsArray != null) {
                    for (i in 0 until modsArray.length()) {
                        val mod = modsArray.optString(i)
                        if (GestureAction.resolveXKeycode(mod) != null) {
                            mods.add(mod)
                        }
                    }
                }
                GestureAction.KeyChord(modifierNames = mods, keycodeName = key)
            }
            else -> null
        }
    }
}

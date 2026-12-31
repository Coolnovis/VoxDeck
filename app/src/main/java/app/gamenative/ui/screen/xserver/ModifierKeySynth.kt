package app.gamenative.ui.screen.xserver

import android.view.KeyEvent

/**
 * Re-creates hardware modifier presses that were consumed before the Activity saw them.
 *
 * A key-filtering accessibility service (a screen reader such as TalkBack or BackTalk) can take a
 * modifier key-down for its own shortcuts and pass on only the keys pressed with it. Those keys
 * still carry the modifier in their metaState. This class tracks what the game holds and turns the
 * difference between that and metaState into synthetic key events, so Ctrl+Tab and the other
 * Ctrl/Shift/Alt combos reach the game.
 */
internal class ModifierKeySynth {
    private val held = LinkedHashSet<Int>()

    /** Sends synthetic modifier events as needed, then [event]; returns [event]'s result. */
    fun dispatch(event: KeyEvent, send: (KeyEvent) -> Boolean): Boolean {
        val action = event.action
        val keyCode = event.keyCode
        val isModifier = keyCode in MODIFIERS

        val desired = LinkedHashSet<Int>()
        for (modifier in MODIFIERS) {
            if (isDownInMeta(event.metaState, modifier)) desired.add(modifier)
        }
        // An UP event releases its own modifier; it must not be pressed from metaState.
        if (action == KeyEvent.ACTION_UP && isModifier) desired.remove(keyCode)

        // The game holds a modifier that metaState no longer reports (its UP was consumed, or it
        // was released while an overlay had the keyboard): release it before this key.
        for (modifier in held.toList()) {
            if (modifier == keyCode && action == KeyEvent.ACTION_UP) continue
            if (modifier !in desired) {
                sendSynthetic(event, modifier, KeyEvent.ACTION_UP, metaWithout(event.metaState, modifier), send)
                held.remove(modifier)
            }
        }

        // metaState reports a modifier held that the game never got a DOWN for.
        for (modifier in desired) {
            if (modifier == keyCode && action == KeyEvent.ACTION_DOWN) continue
            if (modifier !in held) {
                sendSynthetic(event, modifier, KeyEvent.ACTION_DOWN, event.metaState, send)
                held.add(modifier)
            }
        }

        val handled = send(event)

        if (isModifier) {
            if (action == KeyEvent.ACTION_DOWN) {
                held.add(keyCode)
            } else if (action == KeyEvent.ACTION_UP) {
                held.remove(keyCode)
            }
        }
        return handled
    }

    private fun sendSynthetic(
        trigger: KeyEvent,
        keyCode: Int,
        action: Int,
        metaState: Int,
        send: (KeyEvent) -> Boolean,
    ) {
        val time = trigger.eventTime
        val synthetic = KeyEvent(
            time,
            time,
            action,
            keyCode,
            0,
            metaState,
            trigger.deviceId,
            0,
            trigger.flags,
            trigger.source,
        )
        send(synthetic)
    }

    private companion object {
        val MODIFIERS = intArrayOf(
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_SHIFT_RIGHT,
            KeyEvent.KEYCODE_ALT_LEFT,
            KeyEvent.KEYCODE_ALT_RIGHT,
        )

        fun isDownInMeta(metaState: Int, keyCode: Int): Boolean {
            val on = aggregateBit(keyCode)
            if (on == 0 || metaState and on == 0) return false
            if (metaState and modifierBits(keyCode) != 0) return true
            // Some devices report the aggregate bit without a side bit: treat that as the left key.
            return isLeft(keyCode) && metaState and oppositeBit(keyCode) == 0
        }

        fun metaWithout(metaState: Int, keyCode: Int): Int {
            val rest = metaState and modifierBits(keyCode).inv()
            val on = aggregateBit(keyCode)
            if (on == 0) return rest
            return if (rest and oppositeBit(keyCode) != 0) rest or on else rest and on.inv()
        }

        fun isLeft(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_CTRL_LEFT ||
                keyCode == KeyEvent.KEYCODE_SHIFT_LEFT ||
                keyCode == KeyEvent.KEYCODE_ALT_LEFT

        fun modifierBits(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_RIGHT_ON
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_RIGHT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_LEFT_ON
            KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_RIGHT_ON
            else -> 0
        }

        fun aggregateBit(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_ON
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_ON
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_ON
            else -> 0
        }

        fun oppositeBit(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_RIGHT_ON
            KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_RIGHT_ON
            KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_RIGHT_ON
            KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_LEFT_ON
            else -> 0
        }
    }
}

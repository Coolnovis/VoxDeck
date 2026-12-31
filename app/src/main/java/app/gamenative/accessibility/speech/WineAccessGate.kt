package app.gamenative.accessibility.speech

import com.winlator.container.Container

/**
 * Per-container gate for starting Wine Access. The saved switch is the only input: no game name,
 * path, id or catalog check changes the result. An unsaved container defaults to on.
 */
object WineAccessGate {
    const val EXTRA_USE_WINE_ACCESS = "useWineAccess"
    // Key for the spoken progress percentage. An older version saved
    // "speakSetupProgress=false" (the old beep-only default); ignoring that old value lets the
    // new default (beep plus speech) apply.
    const val EXTRA_SPEAK_PROGRESS = "speakSetupProgressPercent"

    fun isEnabled(container: Container): Boolean =
        isEnabled(container.getExtra(EXTRA_USE_WINE_ACCESS, ""))

    internal fun isEnabled(savedValue: String?): Boolean = when (savedValue?.trim()?.lowercase()) {
        "false", "0" -> false
        else -> true
    }

    /**
     * True when setup wizard progress percentages are spoken in addition to the rising beep.
     * On by default (beep plus speech, like NVDA); the beep always plays.
     */
    fun speaksProgress(container: Container): Boolean =
        speaksProgress(container.getExtra(EXTRA_SPEAK_PROGRESS, ""))

    internal fun speaksProgress(savedValue: String?): Boolean = when (savedValue?.trim()?.lowercase()) {
        "false", "0" -> false
        else -> true
    }
}

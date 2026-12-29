package app.gamenative.accessibility.speech

import com.winlator.container.Container

/**
 * Per-container gate for starting Wine Access. The saved switch is the only input: no game name,
 * path, id or catalog check changes the result. An unsaved container defaults to on.
 */
object WineAccessGate {
    const val EXTRA_USE_WINE_ACCESS = "useWineAccess"

    fun isEnabled(container: Container): Boolean =
        isEnabled(container.getExtra(EXTRA_USE_WINE_ACCESS, ""))

    internal fun isEnabled(savedValue: String?): Boolean = when (savedValue?.trim()?.lowercase()) {
        "false", "0" -> false
        else -> true
    }
}

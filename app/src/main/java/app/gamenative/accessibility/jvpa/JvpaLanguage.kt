package app.gamenative.accessibility.jvpa

import android.content.Context
import app.gamenative.PrefManager
import app.gamenative.accessibility.agm.AudiogameRecipe
import app.gamenative.utils.CustomGameScanner
import com.winlator.core.envvars.EnvVars
import java.io.File
import java.util.Locale
import timber.log.Timber

/** One selectable item in the JVPA "Game language" selector. */
data class JvpaLanguageOption(
    /** Empty string for "All languages", or a two-letter ISO 639-1 code (e.g. "en", "fr"). */
    val code: String,
    /** Human-readable label (e.g. "All languages", "English", "French"). */
    val displayName: String,
    /** Number of catalog games available in this language. */
    val gameCount: Int,
) {
    val isAll: Boolean get() = code.isEmpty()
}

/**
 * Mirrors upstream JVPAGames's "Game language" selector (`JVPA_LANGUE_JEU`).
 *
 * In upstream `JVPAGames.exe`:
 * - A "Game language" box sits right above the game list with "All languages"
 *   plus every language offered by at least one game (`languesJeu` in
 *   `catalogue.json`).
 * - Picking a specific language filters the list to games available in that
 *   language AND sets `JVPA_LANGUE_JEU=<code>` when launching a JVPA game, so
 *   the launcher and RetroArch accessibility scripts start in that language
 *   even if the user's screen reader or OS uses another language.
 * - Picking "All languages" shows every game; when launching under Wine on
 *   Android (where there is no Windows `nvda.exe` / `nvda.ini`), VoxDeck
 *   passes the Android device's language when the game supports it so non-English
 *   users do not get stuck on Wine's default English locale.
 */
object JvpaLanguage {

    const val ALL_LANGUAGES_CODE = ""
    const val ENV_JVPA_LANGUE_JEU = "JVPA_LANGUE_JEU"

    private val KNOWN_NAMES: Map<String, String> = mapOf(
        "en" to "English",
        "fr" to "French",
        "es" to "Spanish",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "ru" to "Russian",
        "pl" to "Polish",
        "hr" to "Croatian / Serbian",
        "hi" to "Hindi",
        "ro" to "Romanian",
        "zh" to "Chinese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "vi" to "Vietnamese",
        "th" to "Thai",
    )

    fun normalizeCode(raw: String?): String =
        raw?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_').orEmpty()

    fun displayName(code: String): String {
        val norm = normalizeCode(code)
        if (norm.isEmpty()) return "All languages"
        KNOWN_NAMES[norm]?.let { return it }
        val fromLocale = runCatching { Locale(norm).getDisplayLanguage(Locale.ENGLISH) }.getOrNull().orEmpty()
        return if (fromLocale.isNotBlank() && !fromLocale.equals(norm, ignoreCase = true)) {
            fromLocale.replaceFirstChar { it.uppercase(Locale.ENGLISH) }
        } else {
            norm.uppercase(Locale.ROOT)
        }
    }

    /**
     * Builds the ordered list of options for the "Game language" selector from
     * [recipes]: "All languages" first, followed by every language offered by at
     * least one game, sorted alphabetically by display name.
     */
    fun availableOptions(recipes: List<AudiogameRecipe>): List<JvpaLanguageOption> {
        val counts = LinkedHashMap<String, Int>()
        for (recipe in recipes) {
            val seenForGame = HashSet<String>()
            for (raw in recipe.languages) {
                val code = normalizeCode(raw)
                if (code.isNotEmpty() && seenForGame.add(code)) {
                    counts[code] = (counts[code] ?: 0) + 1
                }
            }
        }
        val specific = counts.entries
            .map { (code, count) ->
                JvpaLanguageOption(
                    code = code,
                    displayName = displayName(code),
                    gameCount = count,
                )
            }
            .sortedBy { it.displayName.lowercase(Locale.ENGLISH) }

        return listOf(
            JvpaLanguageOption(
                code = ALL_LANGUAGES_CODE,
                displayName = "All languages",
                gameCount = recipes.size,
            ),
        ) + specific
    }

    /**
     * Filters [recipes] by [selectedCode]. Empty code returns all games.
     * Games without language metadata (e.g. an older cached catalog before
     * refresh) remain visible so no game disappears unexpectedly offline.
     */
    fun filterRecipes(recipes: List<AudiogameRecipe>, selectedCode: String): List<AudiogameRecipe> {
        val norm = normalizeCode(selectedCode)
        if (norm.isEmpty()) return recipes
        return recipes.filter { recipe ->
            recipe.languages.isEmpty() || recipe.languages.any { normalizeCode(it) == norm }
        }
    }

    /** Concise screen-reader-friendly summary of a game's supported languages for its card. */
    fun formatGameLanguages(languages: List<String>): String {
        val normalized = languages.mapNotNull { normalizeCode(it).takeIf { c -> c.isNotEmpty() } }.distinct()
        if (normalized.isEmpty()) return ""
        if (normalized.size == 1) {
            return "${displayName(normalized.single())} only"
        }
        if (normalized.size <= 6) {
            return normalized.joinToString(", ") { displayName(it) }
        }
        return "${normalized.size} languages"
    }

    /**
     * Resolves the `JVPA_LANGUE_JEU` value to pass to a JVPA game at launch, or
     * null to leave it unset.
     *
     * - If the user explicitly selected a language in the JVPA language selector,
     *   always return that code (matching upstream `JVPAGames.exe`).
     * - If set to "All languages" (empty), forward the Android device's language
     *   when it is a recognized JVPA language and supported by [gameLanguages],
     *   so non-English Android devices get their native language under Wine
     *   while single-language games (e.g. French-only Monkey Island) fall back
     *   cleanly to their own language.
     */
    fun resolveLaunchLanguage(
        selectedCode: String,
        gameLanguages: List<String>,
        deviceLocale: Locale = Locale.getDefault(),
    ): String? {
        val explicit = normalizeCode(selectedCode)
        if (explicit.isNotEmpty()) return explicit

        val deviceCode = normalizeCode(deviceLocale.language)
        if (deviceCode.isEmpty() || deviceCode !in KNOWN_NAMES) return null

        val normGameLangs = gameLanguages.mapNotNull { normalizeCode(it).takeIf { c -> c.isNotEmpty() } }
        if (normGameLangs.isNotEmpty() && deviceCode !in normGameLangs) return null
        return deviceCode
    }

    /**
     * Injects `JVPA_LANGUE_JEU` into [envVars] when launching a JVPA game.
     * A no-op for non-JVPA titles.
     */
    fun applyLaunchEnvironment(
        context: Context,
        appId: String,
        envVars: EnvVars,
    ) {
        val folderPath = CustomGameScanner.getFolderPathFromAppId(appId) ?: return
        if (!JvpaInstaller.isJvpaGameFolder(context, folderPath)) return

        val gameId = File(folderPath).name
        val gameLanguages = runCatching {
            JvpaCatalog.load(context).firstOrNull { it.id == gameId }?.languages
        }.getOrNull().orEmpty()

        val selectedCode = PrefManager.jvpaGameLanguage
        val resolved = resolveLaunchLanguage(selectedCode, gameLanguages)
        if (!resolved.isNullOrBlank()) {
            envVars.put(ENV_JVPA_LANGUE_JEU, resolved)
            Timber.i(
                "[VoxDeckJVPA] Set %s=%s for %s (pref='%s')",
                ENV_JVPA_LANGUE_JEU,
                resolved,
                gameId,
                selectedCode,
            )
        }
    }
}

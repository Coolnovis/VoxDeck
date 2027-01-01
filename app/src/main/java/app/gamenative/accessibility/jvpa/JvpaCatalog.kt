package app.gamenative.accessibility.jvpa

import android.content.Context
import app.gamenative.accessibility.agm.AudiogameCatalog
import app.gamenative.accessibility.agm.AudiogameRecipe
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/** Localized names, descriptions, and full (untruncated) What's New text for one JVPA game. */
data class JvpaGameLocalization(
    val names: Map<String, String> = emptyMap(),
    val descriptions: Map<String, String> = emptyMap(),
    val news: Map<String, String> = emptyMap(),
) {
    fun resolveName(
        selectedLanguage: String,
        fallback: String,
        deviceLocale: Locale = Locale.getDefault(),
    ): String = pickLocalized(names, selectedLanguage, deviceLocale).ifEmpty { fallback }

    fun resolveDescription(
        selectedLanguage: String,
        fallback: String,
        deviceLocale: Locale = Locale.getDefault(),
    ): String = pickLocalized(descriptions, selectedLanguage, deviceLocale).ifEmpty { fallback }

    fun resolveFullNews(
        selectedLanguage: String,
        deviceLocale: Locale = Locale.getDefault(),
    ): String = pickLocalized(news, selectedLanguage, deviceLocale)

    companion object {
        internal fun pickLocalized(
            map: Map<String, String>,
            selectedLanguage: String,
            deviceLocale: Locale = Locale.getDefault(),
        ): String {
            if (map.isEmpty()) return ""
            val explicit = JvpaLanguage.normalizeCode(selectedLanguage)
            if (explicit.isNotEmpty()) {
                map[explicit]?.takeIf { it.isNotBlank() }?.let { return it }
            }
            val device = JvpaLanguage.normalizeCode(deviceLocale.language)
            if (device.isNotEmpty()) {
                map[device]?.takeIf { it.isNotBlank() }?.let { return it }
            }
            map["en"]?.takeIf { it.isNotBlank() }?.let { return it }
            map["fr"]?.takeIf { it.isNotBlank() }?.let { return it }
            return map.values.firstOrNull { it.isNotBlank() }.orEmpty()
        }
    }
}

/** Metadata about the shared RetroArch dependency parsed from the JVPA catalog. */
data class JvpaRetroArchInfo(
    val url: String = JvpaCatalogConverter.DEFAULT_RETROARCH_URL,
    val notes: String = "",
    val newsByLang: Map<String, String> = emptyMap(),
) {
    fun resolveFullNews(
        selectedLanguage: String,
        deviceLocale: Locale = Locale.getDefault(),
    ): String = JvpaGameLocalization.pickLocalized(newsByLang, selectedLanguage, deviceLocale)
        .ifEmpty { notes }
}

/**
 * The JVPA game catalog.
 *
 * [load] is synchronous and offline: it serves the last successfully fetched
 * catalog from the on-disk cache, or the bundled asset on first run.
 * [refresh] is the lazy network path — the JVPA submenu kicks it off in the
 * background when it opens; on success it swaps the in-memory list and
 * rewrites the cache, on any failure it silently keeps what [load] serves.
 */
object JvpaCatalog {
    private const val ASSET_PATH = "voxdeck/jvpa-catalog.json"
    private const val CACHE_RELATIVE_PATH = "VoxDeck/jvpa-catalog.json"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    @Volatile
    private var cached: List<AudiogameRecipe>? = null

    @Volatile
    private var cachedConserver: List<String>? = null

    @Volatile
    private var cachedRetroArchInfo: JvpaRetroArchInfo? = null

    @Volatile
    private var cachedLocalizations: Map<String, JvpaGameLocalization>? = null

    fun load(context: Context): List<AudiogameRecipe> {
        cached?.let { return it }
        val raw = readRawCatalogJson(context) ?: return emptyList()
        val recipes = runCatching { AudiogameCatalog.parseJson(raw) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: loadBundled(context)
        if (recipes != null) {
            cached = recipes
            cachedConserver = parseConserverPatterns(raw)
            cachedRetroArchInfo = parseRetroArchInfo(raw)
            cachedLocalizations = parseLocalizations(raw)
        }
        return recipes ?: emptyList()
    }

    /** Returns per-game localized names, descriptions, and full What's New text. */
    fun loadLocalizations(context: Context): Map<String, JvpaGameLocalization> {
        cachedLocalizations?.let { return it }
        val raw = readRawCatalogJson(context) ?: return emptyMap()
        val parsed = parseLocalizations(raw)
        cachedLocalizations = parsed
        return parsed
    }

    /** Returns the upstream `conserver` patterns (or the built-in fallback list). */
    fun loadConserverPatterns(context: Context): List<String> {
        cachedConserver?.let { return it }
        val raw = readRawCatalogJson(context)
        val parsed = raw?.let { parseConserverPatterns(it) }
            ?.takeIf { it.isNotEmpty() }
            ?: JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS
        cachedConserver = parsed
        return parsed
    }

    /** Returns the RetroArch dependency URL and changelog notes from the catalog. */
    fun loadRetroArchInfo(context: Context): JvpaRetroArchInfo {
        cachedRetroArchInfo?.let { return it }
        val raw = readRawCatalogJson(context)
        val parsed = raw?.let { parseRetroArchInfo(it) } ?: JvpaRetroArchInfo()
        cachedRetroArchInfo = parsed
        return parsed
    }

    private fun readRawCatalogJson(context: Context): String? {
        val cache = cacheFile(context)
        if (cache.isFile) {
            val cachedText = runCatching { cache.readText(Charsets.UTF_8) }.getOrNull()
            if (!cachedText.isNullOrBlank()) {
                val valid = runCatching { AudiogameCatalog.parseJson(cachedText) }.getOrNull()
                if (!valid.isNullOrEmpty()) return cachedText
                Timber.w("[VoxDeckJVPA] Ignoring unreadable cached JVPA catalog")
            }
        }
        return runCatching {
            context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.onFailure { e ->
            Timber.w(e, "[VoxDeckJVPA] Could not load bundled JVPA catalog")
        }.getOrNull()
    }

    private fun loadBundled(context: Context): List<AudiogameRecipe>? = try {
        val json = context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        AudiogameCatalog.parseJson(json).takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        Timber.w(e, "[VoxDeckJVPA] Could not load bundled JVPA catalog")
        null
    }

    internal fun parseConserverPatterns(convertedJson: String): List<String> = try {
        val arr = JSONObject(convertedJson).optJSONArray("conserver")
        if (arr == null || arr.length() == 0) {
            JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS
        } else {
            val list = ArrayList<String>(arr.length() + 1)
            for (i in 0 until arr.length()) {
                val p = arr.optString(i).trim()
                if (p.isNotEmpty()) list.add(p)
            }
            if ("volume_pistes.ini" !in list) list.add("volume_pistes.ini")
            list
        }
    } catch (_: Exception) {
        JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS
    }

    internal fun parseRetroArchInfo(convertedJson: String): JvpaRetroArchInfo = try {
        val obj = JSONObject(convertedJson)
        val url = obj.optString("retroarchUrl").trim()
            .ifEmpty { JvpaCatalogConverter.DEFAULT_RETROARCH_URL }
        val notes = obj.optString("retroarchNotes").trim()
        val newsByLang = readStringMap(obj.optJSONObject("retroarchNews"))
        JvpaRetroArchInfo(url = url, notes = notes, newsByLang = newsByLang)
    } catch (_: Exception) {
        JvpaRetroArchInfo()
    }

    internal fun parseLocalizations(convertedJson: String): Map<String, JvpaGameLocalization> = try {
        val locRoot = JSONObject(convertedJson).optJSONObject("localization") ?: return emptyMap()
        val out = LinkedHashMap<String, JvpaGameLocalization>()
        val keys = locRoot.keys()
        while (keys.hasNext()) {
            val gameId = keys.next()
            val entry = locRoot.optJSONObject(gameId) ?: continue
            out[gameId] = JvpaGameLocalization(
                names = readStringMap(entry.optJSONObject("names")),
                descriptions = readStringMap(entry.optJSONObject("descriptions")),
                news = readStringMap(entry.optJSONObject("news")),
            )
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }

    private fun readStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k).trim()
            if (v.isNotEmpty()) map[k.lowercase(Locale.ROOT)] = v
        }
        return map
    }

    internal fun cacheFile(context: Context): File = File(context.filesDir, CACHE_RELATIVE_PATH)

    internal fun readCacheFile(file: File): List<AudiogameRecipe>? = try {
        if (!file.isFile) {
            null
        } else {
            AudiogameCatalog.parseJson(file.readText(Charsets.UTF_8)).takeIf { it.isNotEmpty() }
        }
    } catch (e: Exception) {
        Timber.w(e, "[VoxDeckJVPA] Ignoring unreadable cached JVPA catalog")
        null
    }

    /** Parses an upstream (live-format) catalogue document. Throws on malformed input. */
    internal fun parseLiveCatalogue(upstreamJson: String): List<AudiogameRecipe> =
        AudiogameCatalog.parseJson(JvpaCatalogConverter.convert(upstreamJson))

    /**
     * Fetches the live catalogue on [Dispatchers.IO] and, on success, replaces
     * the in-memory list and persists the converted catalog as the cache used
     * by later opens. Returns true when the game list changed compared to what
     * was already loaded. Any failure — offline, HTTP error, unparseable data —
     * returns false and leaves the current catalog untouched; callers must not
     * surface it as an error.
     */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val previous = load(context)
            val upstream = fetch(JvpaCatalogConverter.CATALOGUE_URL)
            val converted = JvpaCatalogConverter.convert(upstream)
            val recipes = AudiogameCatalog.parseJson(converted)
            if (recipes.isEmpty()) {
                false
            } else {
                writeCacheFile(cacheFile(context), converted)
                cached = recipes
                cachedConserver = parseConserverPatterns(converted)
                cachedRetroArchInfo = parseRetroArchInfo(converted)
                cachedLocalizations = parseLocalizations(converted)
                recipes != previous
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckJVPA] Catalog refresh failed; keeping current catalog")
            false
        }
    }

    private fun fetch(url: String): String {
        var currentUrl = url
        var redirects = 0
        while (true) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "VoxDeck")
            }
            try {
                val code = connection.responseCode
                if (code in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw IllegalStateException("HTTP $code for $url")
                    }
                    redirects++
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code for $url")
                }
                return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun writeCacheFile(file: File, json: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(json, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(json, Charsets.UTF_8)
            temp.delete()
        }
    }

    /** Test hook: forget the in-memory copy so the next [load] re-reads disk. */
    internal fun resetInMemoryCache() {
        cached = null
        cachedConserver = null
        cachedRetroArchInfo = null
        cachedLocalizations = null
    }
}

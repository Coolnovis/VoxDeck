package app.gamenative.accessibility.jvpa

import org.json.JSONArray
import org.json.JSONObject

/**
 * Converts JVPA's upstream catalogue format — the `catalogue.json` served from
 * jeuxvideopouraveugles.fr, with `paquets` entries typed `jeu` / `dependance` /
 * `logiciel` — into the Audiogame Manager schema that
 * [app.gamenative.accessibility.agm.AudiogameCatalog.parseJson] consumes and
 * that the bundled `voxdeck/jvpa-catalog.json` asset uses.
 *
 * The conversion mirrors the mapping the bundled asset was generated with:
 * English name/description when present, the game zip first in `downloads`
 * followed by each declared dependency (RetroArch) resolved against the whole
 * catalogue, `launcherExe` as "<dossier>/<executable>", win10/win64 defaults,
 * and notes built from the description plus the ROM note and a trimmed
 * "Latest from JVPA" news snippet.
 */
object JvpaCatalogConverter {
    const val CATALOGUE_URL = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/catalogue.json"
    private const val BASE_URL = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/"
    const val DEFAULT_RETROARCH_URL = "${BASE_URL}emulateurs/RetroArch.zip"
    private const val ROM_NOTE =
        "JVPA packages ship without game ROMs: you supply your own game files and import them from the launcher."
    private const val NEWS_PREFIX = " Latest from JVPA: "
    private const val NEWS_MAX_CHARS = 400

    /**
     * Fallback list of user-owned paths from upstream `catalogue.json`'s `conserver`
     * array so updates never overwrite saves, states, ROMs, BIOS files, or audio/volume
     * settings even when loading an older cached catalog.
     */
    val DEFAULT_CONSERVER_PATTERNS: List<String> = listOf(
        "config.ini",
        "netplay/last_ip.txt",
        "**/volume.ini",
        "**/State/",
        "**/SaveRAM/",
        "**/music/states/",
        "config/muds.json",
        "config/muds.json.bak",
        "config/multimud.ini",
        "command/*.ini",
        "music/",
        "roms/",
        "rom/",
        "names_*.lua",
        "hacks.lua",
        "volume_musique.txt",
        "analyses/",
        "saves/",
        "states/",
        "system/",
        "playlists/",
        "config/remaps/",
        "music_state_*.txt",
        "**/music_volume.ini",
        "adresses_detectees.lua",
        "reprise_bizhawk.txt",
        "reprise_bizhawk_faite.txt",
        "netplay_derniere_ip.txt",
        "pilote_son.cfg",
        "volume_emulateur.txt",
        "volume_pistes.ini",
    )

    /** The live file starts with a UTF-8 byte-order mark; org.json rejects it. */
    fun stripBom(text: String): String = text.trimStart('\uFEFF')

    /**
     * Converts an upstream catalogue document into an AGM-schema JSON string,
     * preserving upstream `conserver` patterns and RetroArch dependency metadata
     * for the JVPA updater.
     *
     * Throws on malformed input or when the catalogue contains no games, so
     * callers can treat any failure as "keep the catalog we already have".
     */
    fun convert(upstreamJson: String): String {
        val root = JSONObject(stripBom(upstreamJson))
        val paquets = root.getJSONArray("paquets")
        val byId = HashMap<String, JSONObject>()
        for (i in 0 until paquets.length()) {
            val entry = paquets.getJSONObject(i)
            byId[entry.optString("id")] = entry
        }
        val games = JSONArray()
        val localization = JSONObject()
        for (i in 0 until paquets.length()) {
            val entry = paquets.getJSONObject(i)
            if (entry.optString("type") != "jeu") continue
            games.put(convertGame(entry, byId))
            val id = entry.getString("id")
            localization.put(id, extractLocalization(entry))
        }
        require(games.length() > 0) { "Upstream JVPA catalogue contained no games" }

        val conserver = JSONArray()
        val upstreamConserver = root.optJSONArray("conserver")
        if (upstreamConserver != null && upstreamConserver.length() > 0) {
            for (i in 0 until upstreamConserver.length()) {
                val pattern = upstreamConserver.optString(i).trim()
                if (pattern.isNotEmpty()) conserver.put(pattern)
            }
        } else {
            for (pattern in DEFAULT_CONSERVER_PATTERNS) {
                conserver.put(pattern)
            }
        }

        val retroArchEntry = byId["retroarch"]
        val retroArchUrl = retroArchEntry?.optString("url")
            ?.takeIf { it.isNotBlank() }
            ?.let { absoluteUrl(it) }
            ?: DEFAULT_RETROARCH_URL
        val retroArchNewsObj = extractNewsMap(retroArchEntry)
        val retroArchNews = retroArchNewsObj.optString("en")
            .replace(Regex("\\s+"), " ")
            .trim()
            .let { if (it.isNotEmpty()) truncateNews(it) else "" }

        return JSONObject()
            .put("source", BASE_URL)
            .put("count", games.length())
            .put("conserver", conserver)
            .put("retroarchUrl", retroArchUrl)
            .put("retroarchNotes", retroArchNews)
            .put("retroarchNews", retroArchNewsObj)
            .put("localization", localization)
            .put("games", games)
            .toString()
    }

    private fun extractLocalization(entry: JSONObject): JSONObject {
        val names = JSONObject()
        val descriptions = JSONObject()
        val keys = entry.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = entry.optString(key).trim()
            if (value.isEmpty()) continue
            when {
                key == "nom" -> names.put("fr", value)
                key.startsWith("nom") && key.length == 5 -> {
                    val code = key.substring(3).lowercase()
                    names.put(code, value)
                }
                key == "description" -> descriptions.put("fr", value)
                key.startsWith("description") && key.length == 13 -> {
                    val code = key.substring(11).lowercase()
                    descriptions.put(code, value)
                }
            }
        }
        return JSONObject()
            .put("names", names)
            .put("descriptions", descriptions)
            .put("news", extractNewsMap(entry))
    }

    private fun extractNewsMap(entry: JSONObject?): JSONObject {
        val out = JSONObject()
        val obj = entry?.optJSONObject("nouveautes") ?: return out
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val code = key.trim().lowercase()
            val value = obj.optString(key).trim()
            if (code.isNotEmpty() && value.isNotEmpty()) {
                out.put(code, value)
            }
        }
        return out
    }

    private fun convertGame(entry: JSONObject, byId: Map<String, JSONObject>): JSONObject {
        val downloads = JSONArray()
        downloads.put(absoluteUrl(entry.getString("url")))
        val dependencies = entry.optJSONArray("dependances")
        if (dependencies != null) {
            for (i in 0 until dependencies.length()) {
                val dependency = byId[dependencies.getString(i)] ?: continue
                val dependencyUrl = dependency.optString("url")
                if (dependencyUrl.isNotEmpty()) downloads.put(absoluteUrl(dependencyUrl))
            }
        }
        val name = entry.optString("nomEn").ifEmpty { entry.getString("nom") }
        val description = entry.optString("descriptionEn").ifEmpty { entry.optString("description") }
        val languages = JSONArray()
        val upstreamLanguages = entry.optJSONArray("languesJeu")
        if (upstreamLanguages != null) {
            val seen = HashSet<String>()
            for (i in 0 until upstreamLanguages.length()) {
                val code = upstreamLanguages.optString(i).trim().lowercase()
                if (code.isNotEmpty() && seen.add(code)) {
                    languages.put(code)
                }
            }
        }
        return JSONObject()
            .put("id", entry.getString("id"))
            .put("name", name)
            .put("installType", "zip")
            .put("downloads", downloads)
            .put("launcherExe", "${entry.getString("dossier")}/${entry.getString("executable")}")
            .put("silentArgs", "")
            .put("winVer", "win10")
            .put("wineArch", "win64")
            .put("winetricks", JSONArray())
            .put("usesSapi", false)
            .put("usesTolkOrNvda", true)
            .put("notes", buildNotes(entry, description))
            .put("languages", languages)
    }

    private fun buildNotes(entry: JSONObject, description: String): String {
        val builder = StringBuilder(description)
        if (builder.isNotEmpty()) builder.append(' ')
        builder.append(ROM_NOTE)
        val news = entry.optJSONObject("nouveautes")?.optString("en").orEmpty()
        val normalized = news.replace(Regex("\\s+"), " ").trim()
        if (normalized.isNotEmpty()) {
            builder.append(NEWS_PREFIX)
            builder.append(truncateNews(normalized))
        }
        return builder.toString()
    }

    private fun truncateNews(news: String): String {
        if (news.length <= NEWS_MAX_CHARS) return news
        var cut = news.substring(0, NEWS_MAX_CHARS - 3)
        val lastSpace = cut.lastIndexOf(' ')
        if (lastSpace > 0) cut = cut.substring(0, lastSpace)
        return "$cut..."
    }

    /** Resolves an upstream relative path against the JVPA base URL, percent-encoding each segment. */
    internal fun absoluteUrl(relative: String): String {
        val path = relative.trim().trimStart('/')
        val encoded = path.split('/').joinToString("/") { encodeSegment(it) }
        return BASE_URL + encoded
    }

    private fun encodeSegment(segment: String): String {
        val builder = StringBuilder()
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            val unreserved = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                char == '-' || char == '.' || char == '_' || char == '~'
            if (unreserved) {
                builder.append(char)
            } else {
                builder.append('%').append(String.format("%02X", value))
            }
        }
        return builder.toString()
    }
}

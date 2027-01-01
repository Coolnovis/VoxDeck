package app.gamenative.accessibility.jvpa

import android.content.Context
import app.gamenative.accessibility.agm.AudiogameInstaller
import app.gamenative.accessibility.agm.AudiogameRecipe
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber

/**
 * HTTP version fingerprint for a downloadable JVPA archive (a game zip or
 * shared dependency such as `emulateurs/RetroArch.zip`).
 *
 * Upstream JVPA (`JVPAGames.exe`) tracks updates by comparing server HTTP
 * `Last-Modified` timestamps (and we also record `ETag` and `Content-Length`
 * when the server sends them).
 */
data class JvpaArchiveVersion(
    val url: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastModifiedMs: Long? = null,
    val contentLength: Long? = null,
    val recordedAtMs: Long = 0L,
) {
    /**
     * True when this version represents the same remote artifact as [other].
     * Prefers strong/opaque ETag equality when both carry one, falling back
     * to Last-Modified + Content-Length.
     */
    fun matches(other: JvpaArchiveVersion): Boolean {
        val aTag = etag?.trim().orEmpty()
        val bTag = other.etag?.trim().orEmpty()
        if (aTag.isNotEmpty() && bTag.isNotEmpty()) {
            return aTag == bTag
        }
        if (lastModifiedMs != null && other.lastModifiedMs != null) {
            val timeEqual = kotlin.math.abs(lastModifiedMs - other.lastModifiedMs) <= 1_000L
            if (!timeEqual) return false
            if (contentLength != null && other.contentLength != null) {
                return contentLength == other.contentLength
            }
            return true
        }
        val aLm = lastModified?.trim().orEmpty()
        val bLm = other.lastModified?.trim().orEmpty()
        if (aLm.isNotEmpty() && bLm.isNotEmpty()) {
            if (aLm != bLm) return false
            if (contentLength != null && other.contentLength != null) {
                return contentLength == other.contentLength
            }
            return true
        }
        if (contentLength != null && other.contentLength != null) {
            return contentLength == other.contentLength
        }
        return false
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("url", url)
        if (!etag.isNullOrBlank()) put("etag", etag)
        if (!lastModified.isNullOrBlank()) put("lastModified", lastModified)
        if (lastModifiedMs != null) put("lastModifiedMs", lastModifiedMs)
        if (contentLength != null) put("contentLength", contentLength)
        if (recordedAtMs > 0L) put("recordedAtMs", recordedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): JvpaArchiveVersion? {
            val url = obj.optString("url").trim()
            if (url.isEmpty()) return null
            val lm = obj.optString("lastModified").trim().ifEmpty { null }
            val lmMs = if (obj.has("lastModifiedMs") && !obj.isNull("lastModifiedMs")) {
                obj.optLong("lastModifiedMs")
            } else {
                JvpaUpdateManager.parseHttpDate(lm)
            }
            val length = if (obj.has("contentLength") && !obj.isNull("contentLength")) {
                obj.optLong("contentLength").takeIf { it >= 0L }
            } else {
                null
            }
            return JvpaArchiveVersion(
                url = url,
                etag = obj.optString("etag").trim().ifEmpty { null },
                lastModified = lm,
                lastModifiedMs = lmMs,
                contentLength = length,
                recordedAtMs = obj.optLong("recordedAtMs", 0L),
            )
        }
    }
}

/** Update availability for one installed JVPA game. */
data class JvpaGameUpdateStatus(
    val recipeId: String,
    val gameName: String,
    val gameUpdateAvailable: Boolean,
    val retroArchUpdateAvailable: Boolean,
    val gameRemote: JvpaArchiveVersion? = null,
    val retroArchRemote: JvpaArchiveVersion? = null,
) {
    val hasAnyUpdate: Boolean
        get() = gameUpdateAvailable || retroArchUpdateAvailable

    fun summaryLabel(): String = when {
        gameUpdateAvailable && retroArchUpdateAvailable -> "Update available (game and RetroArch)"
        retroArchUpdateAvailable -> "Update available (RetroArch)"
        gameUpdateAvailable -> "Update available (game)"
        else -> "Up to date"
    }
}

/** Result of checking all installed JVPA games (plus RetroArch) against the upstream server. */
data class JvpaUpdateCheckSummary(
    val byGameId: Map<String, JvpaGameUpdateStatus>,
    val retroArchRemote: JvpaArchiveVersion?,
    val outdatedRetroArchGameIds: List<String>,
) {
    val gamesWithAnyUpdateCount: Int
        get() = byGameId.values.count { it.hasAnyUpdate }

    val retroArchUpdateCount: Int
        get() = outdatedRetroArchGameIds.size
}

/**
 * Tracks installed JVPA package and RetroArch versions, checks upstream HTTP
 * metadata for updates, caches shared dependencies (`RetroArch.zip`) so a
 * 225 MB emulator archive is downloaded at most once across games, and extracts
 * updates cleanly while honoring upstream `conserver` user-file preservation.
 */
object JvpaUpdateManager {

    const val VERSION_MANIFEST_FILE = ".voxdeck_jvpa_versions.json"
    private const val SHARED_CACHE_SUBDIR = "_shared"
    private const val META_SUFFIX = ".meta.json"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val HEAD_TIMEOUT_MS = 10_000
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    /**
     * Grace window when comparing server `Last-Modified` against on-disk file
     * timestamps for legacy installs that predate [VERSION_MANIFEST_FILE].
     */
    internal const val LEGACY_MTIME_GRACE_MS = 60_000L

    private val WINDOWS_ABSOLUTE_PATH = Regex("^[A-Za-z]:")

    /** Test seam: probes remote HTTP metadata for [url]. */
    internal var remoteProber: (String) -> JvpaArchiveVersion? = { url -> probeRemoteArchive(url) }

    fun isRetroArchUrl(url: String): Boolean {
        val path = url.substringBefore('?').lowercase(Locale.ROOT)
        return path.endsWith("/retroarch.zip") || path.contains("/emulateurs/retroarch")
    }

    fun isSharedDependencyUrl(url: String): Boolean {
        val path = url.substringBefore('?').lowercase(Locale.ROOT)
        return path.contains("/emulateurs/")
    }

    internal fun versionManifestFile(installDir: File): File =
        File(installDir, VERSION_MANIFEST_FILE)

    fun readInstalledVersions(installDir: File): Map<String, JvpaArchiveVersion> {
        val file = versionManifestFile(installDir)
        if (!file.isFile) return emptyMap()
        return try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val archives = root.optJSONObject("archives") ?: return emptyMap()
            val out = LinkedHashMap<String, JvpaArchiveVersion>()
            val keys = archives.keys()
            while (keys.hasNext()) {
                val url = keys.next()
                val obj = archives.optJSONObject(url) ?: continue
                val parsed = JvpaArchiveVersion.fromJson(obj) ?: continue
                out[url] = parsed
            }
            out
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckJVPA] Ignoring unreadable version manifest in %s", installDir)
            emptyMap()
        }
    }

    fun writeInstalledVersions(installDir: File, versions: Map<String, JvpaArchiveVersion>) {
        installDir.mkdirs()
        val archives = JSONObject()
        for ((url, version) in versions) {
            archives.put(url, version.toJson())
        }
        val payload = JSONObject()
            .put("schemaVersion", 1)
            .put("archives", archives)
            .toString(2)
        val target = versionManifestFile(installDir)
        val temp = File(installDir, "$VERSION_MANIFEST_FILE.tmp")
        temp.writeText(payload, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(payload, Charsets.UTF_8)
            temp.delete()
        }
    }

    fun recordInstalledVersion(installDir: File, version: JvpaArchiveVersion) {
        val current = readInstalledVersions(installDir).toMutableMap()
        current[version.url] = version
        writeInstalledVersions(installDir, current)
    }

    /**
     * Decides whether [remote] is newer/different than what is currently installed.
     *
     * When [installed] is null (a game installed by an older VoxDeck build before
     * version tracking existed), compares [remote.lastModifiedMs] against
     * [fallbackLocalMtimeMs] (e.g. `RetroArch/retroarch.exe` or launcher `.exe`
     * mtime) so existing installs detect newer upstream archives immediately.
     */
    fun isUpdateAvailable(
        installed: JvpaArchiveVersion?,
        remote: JvpaArchiveVersion?,
        fallbackLocalMtimeMs: Long? = null,
    ): Boolean {
        if (remote == null) return false
        if (installed != null) {
            val aTag = installed.etag?.trim().orEmpty()
            val bTag = remote.etag?.trim().orEmpty()
            if (aTag.isNotEmpty() && bTag.isNotEmpty()) {
                return aTag != bTag
            }
            if (installed.lastModifiedMs != null && remote.lastModifiedMs != null) {
                if (remote.lastModifiedMs > installed.lastModifiedMs + 1_000L) return true
                if (remote.lastModifiedMs < installed.lastModifiedMs - 1_000L) return false
                if (installed.contentLength != null && remote.contentLength != null) {
                    return installed.contentLength != remote.contentLength
                }
                return false
            }
            if (installed.contentLength != null && remote.contentLength != null) {
                return installed.contentLength != remote.contentLength
            }
            return false
        }
        val remoteMs = remote.lastModifiedMs
        if (remoteMs != null && fallbackLocalMtimeMs != null && fallbackLocalMtimeMs > 0L) {
            return remoteMs > fallbackLocalMtimeMs + LEGACY_MTIME_GRACE_MS
        }
        return false
    }

    /**
     * Checks all installed JVPA games (and any legacy RetroArch-bearing folders
     * under `files/VoxDeck/JVPAGames`, such as `sor1`/`sor2`) against upstream
     * HTTP headers. Performs at most one `HEAD` request for `RetroArch.zip` plus
     * one per installed game.
     */
    suspend fun checkForUpdates(
        context: Context,
        recipes: List<AudiogameRecipe>,
    ): JvpaUpdateCheckSummary = withContext(Dispatchers.IO) {
        val retroArchUrl = JvpaCatalog.loadRetroArchInfo(context).url
        val installedRecipes = recipes.filter { JvpaInstaller.isInstalled(context, it) }
        val extraLegacyRetroDirs = findLegacyRetroArchDirs(context, recipes)

        if (installedRecipes.isEmpty() && extraLegacyRetroDirs.isEmpty()) {
            return@withContext JvpaUpdateCheckSummary(
                byGameId = emptyMap(),
                retroArchRemote = null,
                outdatedRetroArchGameIds = emptyList(),
            )
        }

        val retroRemote = runCatching { remoteProber(retroArchUrl) }.getOrNull()
        val byGameId = LinkedHashMap<String, JvpaGameUpdateStatus>()
        val outdatedRetroIds = mutableListOf<String>()

        for (recipe in installedRecipes) {
            val installDir = JvpaInstaller.gameInstallDir(context, recipe)
            val recorded = readInstalledVersions(installDir)

            val gameUrl = recipe.downloads.firstOrNull { !isSharedDependencyUrl(it) }
            val recipeRetroUrl = recipe.downloads.firstOrNull { isRetroArchUrl(it) }

            val gameRemote = gameUrl?.let { runCatching { remoteProber(it) }.getOrNull() }
            val gameFallbackMtime = launcherFileMtime(installDir, recipe)
            val gameOutdated = gameUrl != null && isUpdateAvailable(
                installed = recorded[gameUrl],
                remote = gameRemote,
                fallbackLocalMtimeMs = gameFallbackMtime,
            )

            val effectiveRetroRemote = when {
                recipeRetroUrl == null -> null
                recipeRetroUrl == retroArchUrl -> retroRemote
                else -> runCatching { remoteProber(recipeRetroUrl) }.getOrNull()
            }
            val retroFallbackMtime = retroArchExeMtime(installDir)
            val retroOutdated = recipeRetroUrl != null && isUpdateAvailable(
                installed = recorded[recipeRetroUrl] ?: recorded[retroArchUrl],
                remote = effectiveRetroRemote,
                fallbackLocalMtimeMs = retroFallbackMtime,
            )

            val status = JvpaGameUpdateStatus(
                recipeId = recipe.id,
                gameName = recipe.name,
                gameUpdateAvailable = gameOutdated,
                retroArchUpdateAvailable = retroOutdated,
                gameRemote = gameRemote,
                retroArchRemote = effectiveRetroRemote,
            )
            byGameId[recipe.id] = status
            if (retroOutdated) {
                outdatedRetroIds.add(recipe.id)
            }
        }

        // Also detect outdated RetroArch in legacy JVPA installs no longer in the catalog (e.g. sor1, sor2).
        for (legacyDir in extraLegacyRetroDirs) {
            val recorded = readInstalledVersions(legacyDir)
            val retroOutdated = isUpdateAvailable(
                installed = recorded[retroArchUrl],
                remote = retroRemote,
                fallbackLocalMtimeMs = retroArchExeMtime(legacyDir),
            )
            if (retroOutdated) {
                outdatedRetroIds.add(legacyDir.name)
            }
        }

        JvpaUpdateCheckSummary(
            byGameId = byGameId,
            retroArchRemote = retroRemote,
            outdatedRetroArchGameIds = outdatedRetroIds,
        )
    }

    internal fun findLegacyRetroArchDirs(
        context: Context,
        catalogRecipes: List<AudiogameRecipe>,
    ): List<File> {
        val root = JvpaInstaller.gamesRootDir(context)
        val knownIds = catalogRecipes.mapTo(HashSet()) { it.id }
        return root.listFiles()
            ?.filter { dir ->
                dir.isDirectory &&
                    dir.name !in knownIds &&
                    File(dir, "RetroArch/retroarch.exe").isFile
            }
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }
            ?: emptyList()
    }

    internal fun retroArchExeMtime(installDir: File): Long? {
        val exe = File(installDir, "RetroArch/retroarch.exe")
        if (exe.isFile) return exe.lastModified().takeIf { it > 0L }
        val dir = File(installDir, "RetroArch")
        return if (dir.isDirectory) dir.lastModified().takeIf { it > 0L } else null
    }

    internal fun launcherFileMtime(installDir: File, recipe: AudiogameRecipe): Long? {
        val rel = recipe.launcherExe.replace('\\', '/').trimStart('/')
        if (rel.isNotEmpty()) {
            val direct = File(installDir, rel)
            if (direct.isFile) return direct.lastModified().takeIf { it > 0L }
        }
        val hint = File(installDir, AudiogameInstaller.LAUNCHER_HINT_FILE)
        if (hint.isFile) {
            val hintRel = runCatching { hint.readText().trim() }.getOrNull().orEmpty()
            if (hintRel.isNotEmpty()) {
                val hinted = File(installDir, hintRel)
                if (hinted.isFile) return hinted.lastModified().takeIf { it > 0L }
            }
        }
        return installDir.lastModified().takeIf { it > 0L }
    }

    fun sharedCacheDir(context: Context): File =
        File(context.cacheDir, "${JvpaInstaller.CACHE_DIR_NAME}/$SHARED_CACHE_SUBDIR").apply { mkdirs() }

    /**
     * Ensures [url] is downloaded to [destFile] and returns its [JvpaArchiveVersion].
     *
     * When [reuseIfFresh] is true and [destFile] + its `.meta.json` sidecar already
     * match [remoteProbe] (or a fresh `HEAD` probe), reuses the cached file with
     * zero bytes downloaded.
     */
    fun ensureArchiveDownloaded(
        url: String,
        destFile: File,
        reuseIfFresh: Boolean,
        remoteProbe: JvpaArchiveVersion? = null,
        onPercent: (Int) -> Unit = {},
    ): Pair<File, JvpaArchiveVersion> {
        destFile.parentFile?.mkdirs()
        val metaFile = File(destFile.parentFile, destFile.name + META_SUFFIX)
        if (reuseIfFresh && destFile.isFile && destFile.length() > 0L) {
            val cachedMeta = readCacheMeta(metaFile)
            val remote = remoteProbe ?: runCatching { remoteProber(url) }.getOrNull()
            val sizeMatches = remote?.contentLength == null || destFile.length() == remote.contentLength
            if (cachedMeta != null && remote != null && cachedMeta.matches(remote) && sizeMatches) {
                Timber.i("[VoxDeckJVPA] Reusing up-to-date cached archive %s", destFile.name)
                return destFile to remote.copy(recordedAtMs = System.currentTimeMillis())
            }
        }
        val downloadedMeta = downloadWithMetadata(url, destFile, onPercent)
        writeCacheMeta(metaFile, downloadedMeta)
        return destFile to downloadedMeta
    }

    internal fun readCacheMeta(metaFile: File): JvpaArchiveVersion? {
        if (!metaFile.isFile) return null
        return try {
            JvpaArchiveVersion.fromJson(JSONObject(metaFile.readText(Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
    }

    internal fun writeCacheMeta(metaFile: File, meta: JvpaArchiveVersion) {
        try {
            val temp = File(metaFile.parentFile, metaFile.name + ".tmp")
            temp.writeText(meta.toJson().toString(), Charsets.UTF_8)
            if (!temp.renameTo(metaFile)) {
                metaFile.writeText(meta.toJson().toString(), Charsets.UTF_8)
                temp.delete()
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckJVPA] Could not write cache metadata %s", metaFile)
        }
    }

    /** Sends an HTTP `HEAD` request to retrieve ETag, Last-Modified, and Content-Length. */
    fun probeRemoteArchive(urlStr: String): JvpaArchiveVersion? {
        var currentUrl = urlStr
        var redirects = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                connectTimeout = HEAD_TIMEOUT_MS
                readTimeout = HEAD_TIMEOUT_MS
                setRequestProperty("User-Agent", "VoxDeck")
            }
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) return null
                    redirects++
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) return null
                return extractArchiveVersion(urlStr, conn)
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckJVPA] HEAD probe failed for %s", urlStr)
                return null
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Downloads [urlStr] atomically into [destination] and returns its HTTP metadata. */
    fun downloadWithMetadata(
        urlStr: String,
        destination: File,
        onPercent: (Int) -> Unit = {},
    ): JvpaArchiveVersion {
        var currentUrl = urlStr
        var redirects = 0
        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "VoxDeck")
            }
            try {
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw IllegalStateException("HTTP $code for $urlStr")
                    }
                    redirects++
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code for $urlStr")
                }
                val total = conn.contentLengthLong
                var readTotal = 0L
                var lastMilestone = -1
                destination.parentFile?.mkdirs()
                val tmp = File(destination.parentFile, destination.name + ".part")
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(16_384)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            readTotal += n
                            if (total > 0) {
                                val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                                val milestone = (pct / 25) * 25
                                if (milestone > lastMilestone && milestone in 25..100) {
                                    lastMilestone = milestone
                                    onPercent(milestone)
                                }
                            }
                        }
                    }
                }
                if (destination.exists()) destination.delete()
                if (!tmp.renameTo(destination)) {
                    tmp.copyTo(destination, overwrite = true)
                    tmp.delete()
                }
                val meta = extractArchiveVersion(urlStr, conn)
                return meta.copy(
                    contentLength = meta.contentLength ?: destination.length(),
                    recordedAtMs = System.currentTimeMillis(),
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun extractArchiveVersion(originalUrl: String, conn: HttpURLConnection): JvpaArchiveVersion {
        val etag = conn.getHeaderField("ETag")?.trim()?.ifEmpty { null }
        val lm = conn.getHeaderField("Last-Modified")?.trim()?.ifEmpty { null }
        val lmMs = conn.lastModified.takeIf { it > 0L } ?: parseHttpDate(lm)
        val length = conn.contentLengthLong.takeIf { it >= 0L }
        return JvpaArchiveVersion(
            url = originalUrl,
            etag = etag,
            lastModified = lm,
            lastModifiedMs = lmMs,
            contentLength = length,
            recordedAtMs = System.currentTimeMillis(),
        )
    }

    internal fun parseHttpDate(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val formats = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (pattern in formats) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                val parsed = fmt.parse(header.trim())
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // try next format
            }
        }
        return null
    }

    /**
     * Tests whether [packageRelativePath] (forward-slash relative path inside a
     * JVPA package folder such as `RetroArch/` or `Streets of Rage Collection/`)
     * matches any upstream `conserver` pattern.
     *
     * Supported pattern syntax from `catalogue.json`:
     * - Directory prefixes ending in a slash (e.g. `roms/`, `saves/`, `config/remaps/`)
     * - Recursive directory patterns prefixed with double-star slash (e.g. `State/`, `SaveRAM/`)
     * - Recursive file patterns prefixed with double-star slash (e.g. `volume.ini`)
     * - Single-segment wildcard patterns (e.g. `names_*.lua`, `music_state_*.txt`, or `.ini` files under `command/`)
     * - Exact relative file paths (e.g. `pilote_son.cfg`, `netplay/last_ip.txt`)
     */
    fun matchesConserver(packageRelativePath: String, patterns: List<String>): Boolean {
        val normPath = packageRelativePath.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
        if (normPath.isEmpty()) return false
        for (rawPattern in patterns) {
            val pattern = rawPattern.replace('\\', '/').trim().trimStart('/').lowercase(Locale.ROOT)
            if (pattern.isEmpty()) continue
            if (matchesSingleConserverPattern(normPath, pattern)) return true
        }
        return false
    }

    private fun matchesSingleConserverPattern(path: String, pattern: String): Boolean {
        val isDirPattern = pattern.endsWith("/")
        val isRecursive = pattern.startsWith("**/")
        if (isRecursive && isDirPattern) {
            val dirSuffix = pattern.removePrefix("**/")
            // Matches "state/foo" or "a/b/state/foo"
            return path.startsWith(dirSuffix) || path.contains("/$dirSuffix")
        }
        if (isDirPattern) {
            return path.startsWith(pattern)
        }
        if (isRecursive) {
            val filePattern = pattern.removePrefix("**/")
            if ('/' !in filePattern) {
                val fileName = path.substringAfterLast('/')
                return globSegmentMatches(fileName, filePattern)
            }
            val regex = Regex("^(?:.*/)?" + globToRegexBody(filePattern) + "$")
            return regex.matches(path)
        }
        return globToRegex(pattern).matches(path)
    }

    private fun globSegmentMatches(segment: String, pattern: String): Boolean {
        if ('*' !in pattern && '?' !in pattern) return segment == pattern
        return globToRegex(pattern).matches(segment)
    }

    private fun globToRegex(glob: String): Regex =
        Regex("^" + globToRegexBody(glob) + "$")

    private fun globToRegexBody(glob: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < glob.length) {
            when (val ch = glob[i]) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        sb.append(".*")
                        i++
                    } else {
                        sb.append("[^/]*")
                    }
                }
                '?' -> sb.append("[^/]")
                '(', ')', '[', ']', '{', '}', '.', '+', '^', '$', '|', '\\' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Extracts a JVPA game zip into [targetDir], skipping any destination file
     * that ALREADY exists on disk and matches [conserverPatterns]. On a fresh
     * install all default files are extracted normally; on an update user saves,
     * ROMs, BIOS files, and volume/audio settings are never overwritten.
     */
    fun extractGameZipPreservingConserver(
        zipFile: File,
        targetDir: File,
        conserverPatterns: List<String>,
    ) {
        val canonicalRoot = targetDir.canonicalFile.toPath()
        targetDir.mkdirs()
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                try {
                    val normalizedName = entry.name.replace('\\', '/')
                    val isDirectory = entry.isDirectory || normalizedName.endsWith("/")
                    val relativeName = normalizedName.trimEnd('/')
                    if (relativeName.isEmpty()) continue
                    val relativePath = runCatching { Paths.get(relativeName).normalize() }.getOrNull()
                    if (relativePath == null ||
                        relativePath.isAbsolute ||
                        relativePath.startsWith("..") ||
                        relativePath.toString().isEmpty() ||
                        WINDOWS_ABSOLUTE_PATH.containsMatchIn(relativeName)
                    ) {
                        Timber.w("[VoxDeckJVPA] Skipping unsafe zip entry: %s", entry.name)
                        continue
                    }
                    val outFile = canonicalRoot.resolve(relativePath).normalize().toFile()
                    if (!outFile.canonicalFile.toPath().startsWith(canonicalRoot)) {
                        Timber.w("[VoxDeckJVPA] Skipping unsafe zip entry: %s", entry.name)
                        continue
                    }
                    if (isDirectory) {
                        outFile.mkdirs()
                    } else {
                        // Strip top-level package folder (e.g. "Ready 2 Rumble/volume.ini" -> "volume.ini")
                        val packageRel = relativeName.substringAfter('/', relativeName)
                        if (outFile.isFile && matchesConserver(packageRel, conserverPatterns)) {
                            Timber.d("[VoxDeckJVPA] Preserving user file %s", relativeName)
                            continue
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out ->
                            zis.copyTo(out)
                        }
                    }
                } finally {
                    zis.closeEntry()
                }
            }
        }
    }

    /**
     * Cleanly installs or replaces `<targetDir>/RetroArch` from [retroArchZip].
     *
     * On an existing install, extracts into a temporary staging folder, carries
     * over every user-owned file matching [conserverPatterns] (such as
     * `pilote_son.cfg`, `saves/`, `states/`, `system/`, `playlists/`,
     * `config/remaps/`, and `screenshots/`) from the old `RetroArch/` directory,
     * and swaps the new directory into place with rollback on failure. This
     * eliminates stale cores/DLLs/scripts left behind by older RetroArch builds
     * while preserving every user setting and save file.
     */
    fun extractRetroArchCleanly(
        retroArchZip: File,
        targetDir: File,
        conserverPatterns: List<String>,
    ) {
        targetDir.mkdirs()
        val existingRetro = File(targetDir, "RetroArch")
        if (!existingRetro.isDirectory) {
            extractGameZipPreservingConserver(retroArchZip, targetDir, conserverPatterns)
            return
        }

        val stageDir = File(targetDir, ".voxdeck_retroarch_stage")
        val backupDir = File(targetDir, ".voxdeck_retroarch_backup")
        stageDir.deleteRecursively()
        backupDir.deleteRecursively()

        try {
            extractGameZipPreservingConserver(retroArchZip, stageDir, emptyList())
            val stagedRetro = File(stageDir, "RetroArch").takeIf { it.isDirectory }
                ?: throw IllegalStateException("RetroArch archive did not contain a RetroArch folder")

            // Carry over preserved user files (pilote_son.cfg, saves/, states/, system/, remaps, etc.)
            val effectivePatterns = conserverPatterns + listOf("screenshots/")
            val existingRoot = existingRetro.canonicalFile.toPath()
            for (file in existingRetro.walkTopDown().filter { it.isFile }) {
                val rel = existingRoot.relativize(file.canonicalFile.toPath())
                    .toString()
                    .replace('\\', '/')
                if (matchesConserver(rel, effectivePatterns)) {
                    val dest = File(stagedRetro, rel)
                    dest.parentFile?.mkdirs()
                    file.copyTo(dest, overwrite = true)
                }
            }

            if (!existingRetro.renameTo(backupDir)) {
                throw IllegalStateException("Could not move existing RetroArch folder aside for update")
            }
            if (!stagedRetro.renameTo(existingRetro)) {
                backupDir.renameTo(existingRetro)
                throw IllegalStateException("Could not move updated RetroArch folder into place")
            }
            backupDir.deleteRecursively()
        } catch (e: Exception) {
            if (!existingRetro.isDirectory && backupDir.isDirectory) {
                backupDir.renameTo(existingRetro)
            }
            throw e
        } finally {
            stageDir.deleteRecursively()
        }
    }

    /**
     * When installing the unified Streets of Rage Collection (`sor`), carries
     * over any ROMs, saves, states, and configs from legacy `sor1` / `sor2`
     * installs (non-destructively, mirroring upstream `regroupe` in
     * `catalogue.json`).
     */
    fun migrateLegacyStreetsOfRageIfNeeded(gamesRootDir: File, sorInstallDir: File): Int {
        val sorGameDir = File(sorInstallDir, "Streets of Rage Collection")
        if (!sorGameDir.isDirectory) return 0
        val legacyMappings = listOf(
            "sor1" to "street of rage",
            "sor2" to "street of rage2",
        )
        val dirMappings = listOf(
            "rom" to "roms",
            "saves" to "saves",
            "states" to "states",
            "config" to "config",
            "system" to "system",
            "playlists" to "playlists",
        )
        var copied = 0
        for ((legacyId, legacySubfolder) in legacyMappings) {
            val legacyGameDir = File(File(gamesRootDir, legacyId), legacySubfolder)
            if (!legacyGameDir.isDirectory) continue
            for ((srcRel, dstRel) in dirMappings) {
                val srcDir = File(legacyGameDir, srcRel)
                if (!srcDir.isDirectory) continue
                val dstDir = File(sorGameDir, dstRel)
                val srcRoot = srcDir.canonicalFile.toPath()
                for (file in srcDir.walkTopDown().filter { it.isFile }) {
                    val rel = srcRoot.relativize(file.canonicalFile.toPath())
                        .toString()
                        .replace('\\', '/')
                    val dstFile = File(dstDir, rel)
                    if (!dstFile.exists()) {
                        dstFile.parentFile?.mkdirs()
                        runCatching {
                            file.copyTo(dstFile, overwrite = false)
                            copied++
                        }
                    }
                }
            }
        }
        return copied
    }
}

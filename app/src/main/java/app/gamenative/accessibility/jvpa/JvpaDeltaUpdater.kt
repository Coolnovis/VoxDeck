package app.gamenative.accessibility.jvpa

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject
import timber.log.Timber

/** One file entry from an upstream `<zipUrl>.liste` manifest. */
data class JvpaDeltaEntry(
    /** Relative path inside the install dir, e.g. `RetroArch/retroarch.exe`. */
    val path: String,
    /** Expected byte size of the file. */
    val size: Long,
    /** Upper-case SHA-256 hex digest of the file. */
    val sha256: String,
)

/** Parsed `<zipUrl>.liste` document served beside every JVPA `.zip`. */
data class JvpaDeltaManifest(
    val version: Int,
    val zipSize: Long,
    val zipDateEpochSec: Long,
    val files: List<JvpaDeltaEntry>,
)

/** Computed diff between an on-disk installation and an upstream `.zip.liste`. */
data class JvpaDeltaPlan(
    val toDownload: List<JvpaDeltaEntry>,
    val toDelete: List<File>,
    val totalDownloadBytes: Long,
    val skippedConserverCount: Int,
)

/**
 * Lightweight file-level delta updater mirroring desktop `JVPAGames.exe`'s
 * `MettreAJourParFichiers`.
 *
 * Upstream serves `<zipUrl>.liste` (JSON listing every file's path, size, and
 * SHA-256) and `<zipUrl>.fichiers/<path>` for individual downloads. When only a
 * handful of scripts or cores changed inside a 225–395 MB package, downloading
 * only the changed files saves hundreds of megabytes while verifying every
 * downloaded file's SHA-256 and honoring upstream `conserver` rules.
 *
 * Any mismatch (stale `.liste`, missing individual file, hash mismatch, or too
 * many changed bytes) returns null so the caller falls back seamlessly to the
 * full `.zip` download.
 */
object JvpaDeltaUpdater {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val WINDOWS_ABSOLUTE_PATH = Regex("^[A-Za-z]:")

    /** If changed files exceed this share of the zip size, downloading the compressed zip is better. */
    const val DEFAULT_MAX_RATIO_OF_ZIP = 0.60

    /** Test seam: fetches the text of `<zipUrl>.liste`. */
    internal var textFetcher: (String) -> String? = { url -> fetchText(url) }

    /** Test seam: downloads a single file from `<zipUrl>.fichiers/<path>` into [dest]. */
    internal var fileDownloader: (String, File) -> Boolean = { url, dest -> downloadFile(url, dest) }

    fun listeUrlFor(zipUrl: String): String = "$zipUrl.liste"

    fun fileUrlFor(zipUrl: String, entryPath: String): String {
        val clean = entryPath.replace('\\', '/').trimStart('/')
        val encoded = clean.split('/').joinToString("/") { encodeSegment(it) }
        return "$zipUrl.fichiers/$encoded"
    }

    fun parseListeJson(rawJson: String): JvpaDeltaManifest? {
        return try {
            val root = JSONObject(JvpaCatalogConverter.stripBom(rawJson))
            val version = root.optInt("version", 0)
            val zipSize = root.optLong("zip_taille", -1L)
            val zipDate = root.optLong("zip_date", -1L)
            val arr = root.optJSONArray("fichiers") ?: return null
            val files = ArrayList<JvpaDeltaEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val path = obj.optString("c").replace('\\', '/').trim().trimStart('/')
                val size = obj.optLong("t", -1L)
                val hash = obj.optString("h").trim().uppercase(Locale.ROOT)
                if (path.isEmpty() || size < 0L || hash.length != 64) return null
                if (!isSafeRelativePath(path)) return null
                files.add(JvpaDeltaEntry(path = path, size = size, sha256 = hash))
            }
            if (version != 1 || files.isEmpty()) null else JvpaDeltaManifest(version, zipSize, zipDate, files)
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckJVPA] Could not parse .liste delta manifest")
            null
        }
    }

    /**
     * Verifies that [manifest] matches the live zip's HTTP metadata so we never
     * mix files from an out-of-sync `.liste`.
     */
    fun matchesRemoteArchive(manifest: JvpaDeltaManifest, remote: JvpaArchiveVersion?): Boolean {
        if (manifest.version != 1 || manifest.files.isEmpty()) return false
        if (remote == null) return true
        if (remote.contentLength != null && manifest.zipSize > 0L && manifest.zipSize != remote.contentLength) {
            return false
        }
        if (remote.lastModifiedMs != null && manifest.zipDateEpochSec > 0L) {
            val manifestMs = manifest.zipDateEpochSec * 1000L
            if (kotlin.math.abs(manifestMs - remote.lastModifiedMs) > 2_000L) {
                return false
            }
        }
        return true
    }

    /**
     * Computes which files to download and which stale files to delete for an
     * already-installed package folder under [targetDir]. Returns null when a
     * light update should not be used (fresh install, invalid layout, or too
     * much data changed compared to [manifest.zipSize]).
     */
    fun planDelta(
        manifest: JvpaDeltaManifest,
        targetDir: File,
        conserverPatterns: List<String>,
        maxRatioOfZip: Double = DEFAULT_MAX_RATIO_OF_ZIP,
    ): JvpaDeltaPlan? {
        val topDirs = manifest.files.map { it.path.substringBefore('/') }.distinct()
        if (topDirs.size != 1) return null
        val packageRootName = topDirs.single()
        val packageRootDir = File(targetDir, packageRootName)
        if (!packageRootDir.isDirectory) return null

        val effectiveConserver = conserverPatterns + listOf("screenshots/")
        val toDownload = mutableListOf<JvpaDeltaEntry>()
        val manifestPathSet = HashSet<String>(manifest.files.size)
        var totalBytes = 0L
        var skippedConserver = 0

        for (entry in manifest.files) {
            manifestPathSet.add(entry.path.lowercase(Locale.ROOT))
            val packageRel = entry.path.substringAfter('/', entry.path)
            val localFile = File(targetDir, entry.path)

            // Never overwrite an existing user-owned file matched by conserver.
            if (localFile.isFile && JvpaUpdateManager.matchesConserver(packageRel, effectiveConserver)) {
                skippedConserver++
                continue
            }

            // If VoxDeck patched this speech DLL (keeping .voxdeck.orig beside it),
            // compare against the original backup so we don't needlessly re-download it.
            val checkFile = speechBridgeOriginalIfPatched(localFile) ?: localFile
            val unchanged = checkFile.isFile &&
                checkFile.length() == entry.size &&
                sha256Hex(checkFile).equals(entry.sha256, ignoreCase = true)
            if (!unchanged) {
                toDownload.add(entry)
                totalBytes += entry.size
            }
        }

        if (manifest.zipSize > 0L && totalBytes > (manifest.zipSize * maxRatioOfZip).toLong()) {
            Timber.i(
                "[VoxDeckJVPA] Delta too large (%d bytes vs zip %d bytes); using full zip",
                totalBytes,
                manifest.zipSize,
            )
            return null
        }

        val toDelete = mutableListOf<File>()
        val targetCanonical = targetDir.canonicalFile.toPath()
        for (existing in packageRootDir.walkTopDown().filter { it.isFile }) {
            val relFromTarget = targetCanonical.relativize(existing.canonicalFile.toPath())
                .toString()
                .replace('\\', '/')
            if (relFromTarget.lowercase(Locale.ROOT) in manifestPathSet) continue
            val name = existing.name
            if (name.startsWith(".voxdeck") || name.endsWith(".voxdeck.orig")) continue
            val packageRel = relFromTarget.substringAfter('/', relFromTarget)
            if (JvpaUpdateManager.matchesConserver(packageRel, effectiveConserver)) continue
            toDelete.add(existing)
        }

        return JvpaDeltaPlan(
            toDownload = toDownload,
            toDelete = toDelete,
            totalDownloadBytes = totalBytes,
            skippedConserverCount = skippedConserver,
        )
    }

    /**
     * Attempts a lightweight file-level update of an already-installed package
     * under [targetDir]. Returns the updated [JvpaArchiveVersion] on success,
     * or null if the caller should fall back to downloading the full `.zip`.
     */
    fun tryApplyDeltaUpdate(
        zipUrl: String,
        remoteProbe: JvpaArchiveVersion?,
        targetDir: File,
        conserverPatterns: List<String>,
        sharedDeltaCacheDir: File?,
        label: String,
        onProgress: (String) -> Unit,
    ): JvpaArchiveVersion? {
        val listeRaw = runCatching { textFetcher(listeUrlFor(zipUrl)) }.getOrNull() ?: return null
        val manifest = parseListeJson(listeRaw) ?: return null
        if (!matchesRemoteArchive(manifest, remoteProbe)) {
            Timber.i("[VoxDeckJVPA] .liste for %s does not match live zip metadata; using full zip", label)
            return null
        }
        val plan = planDelta(manifest, targetDir, conserverPatterns) ?: return null

        if (plan.toDownload.isEmpty() && plan.toDelete.isEmpty()) {
            Timber.i("[VoxDeckJVPA] Light update for %s: all files already match", label)
            return buildAppliedVersion(zipUrl, remoteProbe, manifest)
        }

        Timber.i(
            "[VoxDeckJVPA] Light update for %s: %d file(s) (%d bytes), %d stale file(s) to remove",
            label,
            plan.toDownload.size,
            plan.totalDownloadBytes,
            plan.toDelete.size,
        )
        sharedDeltaCacheDir?.mkdirs()

        val canonicalRoot = targetDir.canonicalFile.toPath()
        val total = plan.toDownload.size
        plan.toDownload.forEachIndexed { idx, entry ->
            if (idx == 0 || (idx + 1) == total || (idx + 1) % 5 == 0) {
                onProgress("Light update for $label (${idx + 1} of $total files)")
            }
            val destFile = canonicalRoot.resolve(Paths.get(entry.path).normalize()).normalize().toFile()
            if (!destFile.canonicalFile.toPath().startsWith(canonicalRoot)) {
                return null
            }
            val cachedBlob = sharedDeltaCacheDir?.let { File(it, "${entry.sha256}.bin") }
            val tempFile = File(destFile.parentFile ?: targetDir, ".${destFile.name}.jvpa_new")
            destFile.parentFile?.mkdirs()
            try {
                val fromCache = cachedBlob != null &&
                    cachedBlob.isFile &&
                    cachedBlob.length() == entry.size &&
                    sha256Hex(cachedBlob).equals(entry.sha256, ignoreCase = true)

                if (fromCache) {
                    cachedBlob!!.copyTo(tempFile, overwrite = true)
                } else {
                    val ok = fileDownloader(fileUrlFor(zipUrl, entry.path), tempFile)
                    if (!ok || !tempFile.isFile) {
                        tempFile.delete()
                        return null
                    }
                    if (tempFile.length() != entry.size || !sha256Hex(tempFile).equals(entry.sha256, ignoreCase = true)) {
                        Timber.w("[VoxDeckJVPA] SHA-256 mismatch during light update for %s", entry.path)
                        tempFile.delete()
                        return null
                    }
                    if (cachedBlob != null) {
                        runCatching {
                            val cacheTmp = File(sharedDeltaCacheDir, ".${entry.sha256}.tmp")
                            tempFile.copyTo(cacheTmp, overwrite = true)
                            if (!cacheTmp.renameTo(cachedBlob)) {
                                cacheTmp.copyTo(cachedBlob, overwrite = true)
                                cacheTmp.delete()
                            }
                        }
                    }
                }

                // If replacing a speech DLL that had an old .voxdeck.orig backup, clear the stale backup
                // so patchBundledSpeechDlls records the new upstream DLL cleanly.
                val speechBackup = File(destFile.parentFile, "${destFile.name}.voxdeck.orig")
                if (speechBackup.isFile) {
                    speechBackup.delete()
                }
                if (destFile.exists()) destFile.delete()
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckJVPA] Light update failed on %s; falling back to full zip", entry.path)
                tempFile.delete()
                return null
            }
        }

        for (stale in plan.toDelete) {
            runCatching { stale.delete() }
        }

        return buildAppliedVersion(zipUrl, remoteProbe, manifest)
    }

    private fun buildAppliedVersion(
        zipUrl: String,
        remoteProbe: JvpaArchiveVersion?,
        manifest: JvpaDeltaManifest,
    ): JvpaArchiveVersion {
        val now = System.currentTimeMillis()
        if (remoteProbe != null) {
            return remoteProbe.copy(recordedAtMs = now)
        }
        return JvpaArchiveVersion(
            url = zipUrl,
            lastModifiedMs = if (manifest.zipDateEpochSec > 0L) manifest.zipDateEpochSec * 1000L else null,
            contentLength = if (manifest.zipSize > 0L) manifest.zipSize else null,
            recordedAtMs = now,
        )
    }

    private fun speechBridgeOriginalIfPatched(localFile: File): File? {
        val lower = localFile.name.lowercase(Locale.ROOT)
        if (lower != "nvdacontrollerclient64.dll" &&
            lower != "nvdacontrollerclient32.dll" &&
            lower != "tolk.dll"
        ) {
            return null
        }
        val backup = File(localFile.parentFile, "${localFile.name}.voxdeck.orig")
        return if (backup.isFile) backup else null
    }

    internal fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(file.inputStream()).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02X".format(it) }
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || WINDOWS_ABSOLUTE_PATH.containsMatchIn(path)) return false
        val normalized = runCatching { Paths.get(path).normalize() }.getOrNull() ?: return false
        return !normalized.isAbsolute && !normalized.startsWith("..") && normalized.toString().isNotEmpty()
    }

    private fun encodeSegment(segment: String): String {
        val builder = StringBuilder()
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val ch = value.toChar()
            val unreserved = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '.' || ch == '_' || ch == '~'
            if (unreserved) {
                builder.append(ch)
            } else {
                builder.append('%').append(String.format("%02X", value))
            }
        }
        return builder.toString()
    }

    private fun fetchText(urlStr: String): String? {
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
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) return null
                    redirects++
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) return null
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun downloadFile(urlStr: String, destination: File): Boolean {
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
                    if (location.isNullOrBlank() || redirects >= MAX_REDIRECTS) return false
                    redirects++
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) return false
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(destination).use { output ->
                        val buf = ByteArray(16_384)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                    }
                }
                return true
            } catch (_: Exception) {
                return false
            } finally {
                conn.disconnect()
            }
        }
    }
}

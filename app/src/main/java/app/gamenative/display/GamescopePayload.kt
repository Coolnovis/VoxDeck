package app.gamenative.display

import android.content.Context
import app.gamenative.service.SteamService
import app.gamenative.utils.AssetUtils
import com.winlator.core.TarCompressorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

/**
 * Versioned gamescope payload (gamescope, XWayland, scaling clients), staged before a gamescope session.
 *
 * Two payloads are kept:
 *  - non-Mali GPUs stage the standard payload ([ARCHIVE]) shipped in the APK assets (VoxDeck's
 *    non-Mali payload with the rebuilt `bin/Xwayland` below);
 *  - Mali GPUs stage the matched GameNative 20261223.1 payload ([MALI_ARCHIVE]) with VoxDeck's
 *    rebuilt `bin/gamescope` (A59: shm buffers upload on every commit, DroidDeck 0927; A60: a
 *    shm import is a plain device-local image on a gamenative-drm session, not a scan-out pool
 *    buffer per commit; A61: a scan-out image whose pool stride is the tight pitch keeps its
 *    DRM modifier list, so the gn-vkshim ICD backs it with a daemon pool buffer; A62:
 *    present-path diagnostics and the pool-safe scan-out storage shadow on a gamenative-drm
 *    session, A63: a shm Wayland commit is signaled ready on a gamenative-drm session instead
 *    of polling a memory fence, with a waiter-failure fallback and commit/focus diagnostics)
 *    and
 *    `bin/Xwayland` swapped in. It carries the Android 17 Mali fixes (optional dma-buf
 *    export and modifiers in gamescope, AHB import for gamescope in the WSI proxy) and must run
 *    with the matching upstream daemon (`libgamenative_drm_mali.so`) and `libgndrm_shim.so`; see
 *    tools/gamescope/PATCHES.md. Every Mali gamescope session stages it, whether Venus is on or off.
 * Both payloads replace `bin/Xwayland` with a build that takes the payload directory from
 * `WLR_XWAYLAND` instead of GameNative's hardcoded `/data/user/0/app.gamenative/files/gamescope`.
 * Without that, Xwayland cannot find xkbcomp or the XKB rules under VoxDeck's package name and
 * gamescope fails to initialize wlserver.
 * The payload directory is shared, so the install stamp records which payload is staged and
 * [ensure] replaces a payload that belongs to the other variant. GameNative's published archive is
 * only a download fallback for builds that ship no standard payload asset.
 */
object GamescopePayload {
    const val VERSION = "20261226.1-voxdeck"
    const val ARCHIVE = "gamescope-gamenative-$VERSION.tzst"
    const val MALI_VERSION = "20261227.2-mali"
    const val MALI_ARCHIVE = "gamescope-gamenative-$MALI_VERSION.tzst"
    /** GameNative's published payload; the download fallback when [ARCHIVE] is not shipped. */
    const val PUBLISHED_VERSION = "20261121.1"
    const val PUBLISHED_ARCHIVE = "gamescope-gamenative-$PUBLISHED_VERSION.tzst"
    private const val STAMP = ".payload.version"

    fun directory(filesDir: File): File = GamescopeSettings.gamescopeDir(filesDir)

    fun versionFor(mali: Boolean): String = if (mali) MALI_VERSION else VERSION

    fun archiveFor(mali: Boolean): String = if (mali) MALI_ARCHIVE else ARCHIVE

    fun isReady(filesDir: File, mali: Boolean = false): Boolean {
        val dir = directory(filesDir)
        return File(dir, "bin").isDirectory && readStamp(filesDir) == versionFor(mali)
    }

    suspend fun ensure(
        context: Context,
        mali: Boolean = false,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val filesDir = context.filesDir
        val target = directory(filesDir)
        val expected = versionFor(mali)
        val stamp = readStamp(filesDir)
        if (stamp == expected) return@withContext target
        if (!mali && stamp == PUBLISHED_VERSION && File(target, "bin").isDirectory &&
            !hasAsset(context, ARCHIVE)
        ) {
            // A build without the shipped standard asset keeps GameNative's published
            // payload (its Xwayland only works under GameNative's own package name).
            return@withContext target
        }
        val archiveName = archiveFor(mali)
        val archive = File(filesDir, archiveName)
        if (!archive.isFile || archive.length() == 0L) {
            archive.delete()
            // A payload shipped inside the APK wins over the download: it is the
            // build that was exercised with this app, and it needs no network.
            if (copyFromAssets(context, archive, archiveName)) {
                onProgress(1.0f)
            } else if (mali) {
                archive.delete()
                error("Mali gamescope payload $archiveName is missing from the APK")
            } else {
                val published = File(filesDir, PUBLISHED_ARCHIVE)
                published.delete()
                try {
                    SteamService.fetchFileWithFallback(PUBLISHED_ARCHIVE, published, context, onProgress)
                } catch (e: Exception) {
                    published.delete()
                    throw e
                }
                return@withContext install(published, filesDir, PUBLISHED_VERSION)
            }
        }
        install(archive, filesDir, expected)
    }

    private fun readStamp(filesDir: File): String? =
        runCatching { File(directory(filesDir), STAMP).readText().trim() }.getOrNull()

    private fun hasAsset(context: Context, archiveName: String): Boolean =
        runCatching { context.assets.open(archiveName).close() }.isSuccess

    /** Whether this APK carries [archiveName], and if so, copy it out to [dest]. */
    private fun copyFromAssets(context: Context, dest: File, archiveName: String): Boolean {
        val assets = context.assets
        if (!hasAsset(context, archiveName)) return false
        return runCatching {
            assets.open(archiveName).use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        }
            .onFailure {
                Timber.w(it, "Failed to copy $archiveName from assets")
                dest.delete()
            }
            .isSuccess
    }

    @Synchronized
    internal fun install(archive: File, filesDir: File, version: String = VERSION): File {
        val target = directory(filesDir)
        if (readStamp(filesDir) == version && File(target, "bin").isDirectory) return target
        val tempDir = File(target.parentFile, "${target.name}.tmp")
        AssetUtils.deleteTree(tempDir)
        tempDir.mkdirs()
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, tempDir)) {
            AssetUtils.deleteTree(tempDir)
            archive.delete()
            error("Failed to extract ${archive.name}")
        }
        File(tempDir, STAMP).writeText(version)
        AssetUtils.deleteTree(target)
        if (!tempDir.renameTo(target)) {
            AssetUtils.deleteTree(tempDir)
            error("Failed to promote ${archive.name}")
        }
        archive.delete()
        Timber.i("Gamescope payload $version ready at ${target.absolutePath}")
        return target
    }
}

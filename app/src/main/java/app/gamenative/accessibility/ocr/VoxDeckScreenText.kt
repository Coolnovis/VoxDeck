package app.gamenative.accessibility.ocr

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import app.gamenative.display.GameNativeDrm
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.winlator.widget.XServerView
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Reads the text drawn on the game screen, for games and installers that show text a screen
 * reader can't reach (Wine draws everything onto one surface).
 *
 * On X11 the game's own surface is copied with PixelCopy, so VoxDeck's overlay and dialogs on top
 * of it never end up in the picture. On Gamescope the frames are published straight to a
 * SurfaceControl layer owned by the gndrm daemon, not queued on the SurfaceView's Surface, so
 * PixelCopy has nothing to read. Read Screen copies that layer's current buffer once through the
 * daemon's native JNI call (cropped to the source rectangle the layer is showing) and never asks
 * gamescope for a screenshot, so gamescope and the game container stay untouched. Recognition uses
 * ML Kit's bundled Latin model, which runs on the device and needs no network or Google Play
 * services.
 */
object VoxDeckScreenText {

    sealed class Result {
        /** Lines in reading order: top to bottom, then left to right. */
        data class Text(val lines: List<String>) : Result()
        data class Failed(val reason: String) : Result()
    }

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun read(root: View): Result {
        val surface = withContext(Dispatchers.Main) { findGameSurface(root.rootView) }
            ?: return Result.Failed("No game screen found. Start a game first.")
        val gamescope = withContext(Dispatchers.Main) {
            (surface as? XServerView)?.isGamescopeMode == true
        }
        val source = if (gamescope) "gamescope-layer" else "pixelcopy"
        Timber.i(
            "[VoxDeckOCR] read screen source=%s surface=%dx%d",
            source,
            surface.width,
            surface.height,
        )
        return readWithRetries(source) {
            val bitmap = if (gamescope) captureGamescopeLayer() else capture(surface)
            if (bitmap == null) {
                Timber.w("[VoxDeckOCR] capture failed source=%s", source)
                Result.Failed("Couldn't capture the game screen.")
            } else {
                try {
                    recognize(bitmap)
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    /**
     * Runs one capture and recognition ([attempt]) up to [maxAttempts] times for a single Read
     * Screen tap. A frame with no lines, a black dead frame or a failed capture is retried after
     * [retryDelayMs]. A result with lines returns at once. The empty result (or the failure) is
     * returned only after every attempt has failed, so a dead frame from a closing game never
     * announces an empty screen when a later capture in the same tap has the text.
     */
    internal suspend fun readWithRetries(
        source: String,
        maxAttempts: Int = CAPTURE_ATTEMPTS,
        retryDelayMs: Long = CAPTURE_RETRY_DELAY_MS,
        sleep: suspend (Long) -> Unit = { delay(it) },
        attempt: suspend () -> Result,
    ): Result {
        val attempts = maxAttempts.coerceAtLeast(1)
        var empty: Result.Text? = null
        var failure: Result.Failed? = null
        for (index in 1..attempts) {
            val started = SystemClock.elapsedRealtime()
            val result = attempt()
            val elapsed = SystemClock.elapsedRealtime() - started
            when (result) {
                is Result.Text -> if (result.lines.isNotEmpty()) {
                    Timber.i(
                        "[VoxDeckOCR] attempt=%d/%d source=%s result=text lines=%d ms=%d",
                        index, attempts, source, result.lines.size, elapsed,
                    )
                    Timber.i(
                        "[VoxDeckOCR] read screen result=text lines=%d attempts=%d",
                        result.lines.size, index,
                    )
                    return result
                } else {
                    empty = result
                    Timber.i(
                        "[VoxDeckOCR] attempt=%d/%d source=%s result=no-lines lines=0 ms=%d",
                        index, attempts, source, elapsed,
                    )
                }
                is Result.Failed -> {
                    failure = result
                    Timber.w(
                        "[VoxDeckOCR] attempt=%d/%d source=%s result=failed reason=%s ms=%d",
                        index, attempts, source, result.reason, elapsed,
                    )
                }
            }
            if (index < attempts) {
                Timber.i(
                    "[VoxDeckOCR] retry attempt=%d/%d source=%s wait=%dms",
                    index + 1, attempts, source, retryDelayMs,
                )
                sleep(retryDelayMs)
            }
        }
        val emptyResult = empty
        if (emptyResult != null) {
            Timber.i("[VoxDeckOCR] read screen result=no-text attempts=%d", attempts)
            return emptyResult
        }
        val failed = failure ?: Result.Failed("Couldn't capture the game screen.")
        Timber.w("[VoxDeckOCR] read screen result=failed attempts=%d reason=%s", attempts, failed.reason)
        return failed
    }

    /** The largest visible SurfaceView in the window: the Wine X server's screen. */
    private fun findGameSurface(view: View): SurfaceView? {
        var best: SurfaceView? = null
        var bestArea = 0L
        fun visit(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is SurfaceView && v.holder.surface?.isValid == true) {
                val area = v.width.toLong() * v.height.toLong()
                if (area > bestArea) {
                    best = v
                    bestArea = area
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
        }
        visit(view)
        return best
    }

    private suspend fun capture(surface: SurfaceView): Bitmap? {
        val width = surface.width
        val height = surface.height
        if (width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val thread = HandlerThread("VoxDeckScreenText").apply { start() }
        return try {
            val result = withTimeoutOrNull(PIXEL_COPY_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    try {
                        PixelCopy.request(surface, bitmap, { code ->
                            if (cont.isActive) cont.resume(code)
                        }, Handler(thread.looper))
                    } catch (t: Throwable) {
                        Timber.w(t, "[VoxDeckOCR] PixelCopy request failed")
                        if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
                    }
                }
            }
            if (result == PixelCopy.SUCCESS) {
                bitmap
            } else {
                Timber.w(
                    "[VoxDeckOCR] PixelCopy returned %s",
                    result?.toString() ?: "timeout",
                )
                bitmap.recycle()
                null
            }
        } finally {
            thread.quitSafely()
        }
    }

    /**
     * Gamescope's presenter owns a SurfaceControl layer whose buffer is the game frame currently on
     * screen. [GameNativeDrm.nativeGrabLayer] copies that buffer once on the calling thread, cropped
     * to the source rectangle the layer is showing; no gamescope concommand is involved.
     */
    private suspend fun captureGamescopeLayer(): Bitmap? = withContext(Dispatchers.Default) {
        val info = IntArray(LAYER_INFO_SIZE)
        val pixels = try {
            if (GameNativeDrm.isLoaded) GameNativeDrm.nativeGrabLayer(info) else null
        } catch (t: Throwable) {
            Timber.w(t, "[VoxDeckOCR] Gamescope layer grab failed")
            null
        }
        val bitmap = layerBitmap(pixels, info)
        if (bitmap == null) {
            Timber.w(
                "[VoxDeckOCR] Gamescope layer grab returned no frame pixels=%s info=%s",
                pixels?.size ?: "null",
                info.joinToString(","),
            )
            return@withContext null
        }
        Timber.i(
            "[VoxDeckOCR] Gamescope layer grabbed %dx%d from %dx%d crop=(%d,%d)-(%d,%d)",
            bitmap.width,
            bitmap.height,
            info[2],
            info[3],
            info[4],
            info[5],
            info[6],
            info[7],
        )
        bitmap
    }

    /** Build a bitmap from native ARGB_8888 pixels and the `[width, height, ...]` info array. */
    internal fun layerBitmap(pixels: IntArray?, info: IntArray): Bitmap? {
        if (pixels == null || info.size < 2) return null
        val width = info[0]
        val height = info[1]
        if (width <= 0 || height <= 0 || width > MAX_LAYER_SIDE || height > MAX_LAYER_SIDE) return null
        val expected = width.toLong() * height.toLong()
        if (pixels.size.toLong() < expected) return null
        return try {
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            Timber.w(t, "[VoxDeckOCR] Could not build %dx%d bitmap from layer grab", width, height)
            null
        }
    }

    private suspend fun recognize(bitmap: Bitmap): Result = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { text ->
                val lines = text.textBlocks
                    .flatMap { block -> block.lines }
                    .mapNotNull { line ->
                        val box = line.boundingBox ?: return@mapNotNull null
                        val content = line.text.trim()
                        if (content.isEmpty()) null else Triple(box.top, box.left, content)
                    }
                    // Group lines whose tops are within a few pixels into one row, so text side by
                    // side (buttons, columns) reads left to right.
                    .sortedWith(compareBy<Triple<Int, Int, String>>({ it.first / ROW_TOLERANCE_PX }, { it.second }))
                    .map { it.third }
                if (cont.isActive) cont.resume(Result.Text(lines))
            }
            .addOnFailureListener { e ->
                Timber.w(e, "[VoxDeckOCR] Text recognition failed")
                if (cont.isActive) cont.resume(Result.Failed("Text recognition failed: ${e.message ?: e.javaClass.simpleName}"))
            }
    }

    private const val ROW_TOLERANCE_PX = 12
    private const val PIXEL_COPY_TIMEOUT_MS = 3_000L
    private const val LAYER_INFO_SIZE = 8
    private const val MAX_LAYER_SIDE = 8192
    /** Capture attempts for one Read Screen tap before an empty or failed result is returned. */
    private const val CAPTURE_ATTEMPTS = 3
    /** Wait between capture attempts; a closing game can show a dead or black frame first. */
    private const val CAPTURE_RETRY_DELAY_MS = 300L
}

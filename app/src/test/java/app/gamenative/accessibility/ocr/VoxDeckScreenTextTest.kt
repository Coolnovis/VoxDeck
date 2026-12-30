package app.gamenative.accessibility.ocr

import androidx.test.core.app.ApplicationProvider
import com.winlator.widget.XServerView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoxDeckScreenTextTest {

    @Test
    fun `layer pixels build a bitmap with the reported cropped geometry`() {
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
            0xFF0000FF.toInt(), 0xFFFFFFFF.toInt(),
        )
        val info = intArrayOf(2, 2, 4, 4, 0, 0, 2, 2)
        val bitmap = VoxDeckScreenText.layerBitmap(pixels, info)
        assertNotNull(bitmap)
        assertEquals(2, bitmap!!.width)
        assertEquals(2, bitmap.height)
        assertEquals(0xFFFF0000.toInt(), bitmap.getPixel(0, 0))
        bitmap.recycle()
    }

    @Test
    fun `layer bitmap rejects missing or short pixels`() {
        val info = intArrayOf(2, 2, 4, 4, 0, 0, 2, 2)
        assertNull(VoxDeckScreenText.layerBitmap(null, info))
        assertNull(VoxDeckScreenText.layerBitmap(IntArray(3), info))
        assertNull(VoxDeckScreenText.layerBitmap(IntArray(4), intArrayOf(0, 2)))
    }

    @Test
    fun `XServerView reports gamescope mode for capture routing`() {
        val view = XServerView(ApplicationProvider.getApplicationContext<android.content.Context>(), null, "none")
        assertFalse(view.isGamescopeMode)
        view.setGamescopeMode(true)
        assertTrue(view.isGamescopeMode)
    }

    @Test
    fun `a retry that finds lines returns them and never the empty result`() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = VoxDeckScreenText.readWithRetries(
            source = "pixelcopy",
            maxAttempts = 3,
            retryDelayMs = 300L,
            sleep = { delays.add(it) },
            attempt = {
                calls++
                if (calls == 1) {
                    VoxDeckScreenText.Result.Text(emptyList())
                } else {
                    VoxDeckScreenText.Result.Text(listOf("Play", "Quit"))
                }
            },
        )
        assertEquals(VoxDeckScreenText.Result.Text(listOf("Play", "Quit")), result)
        assertEquals(2, calls)
        assertEquals(listOf(300L), delays)
    }

    @Test
    fun `empty result is held back until every attempt returns no lines`() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = VoxDeckScreenText.readWithRetries(
            source = "gamescope-layer",
            maxAttempts = 3,
            retryDelayMs = 250L,
            sleep = { delays.add(it) },
            attempt = {
                calls++
                VoxDeckScreenText.Result.Text(emptyList())
            },
        )
        assertEquals(VoxDeckScreenText.Result.Text(emptyList()), result)
        assertEquals(3, calls)
        assertEquals(listOf(250L, 250L), delays)
    }

    @Test
    fun `lines on the first attempt stop at once`() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = VoxDeckScreenText.readWithRetries(
            source = "pixelcopy",
            maxAttempts = 3,
            retryDelayMs = 300L,
            sleep = { delays.add(it) },
            attempt = {
                calls++
                VoxDeckScreenText.Result.Text(listOf("Welcome"))
            },
        )
        assertEquals(VoxDeckScreenText.Result.Text(listOf("Welcome")), result)
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `every failed capture returns the capture failure after all attempts`() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = VoxDeckScreenText.readWithRetries(
            source = "pixelcopy",
            maxAttempts = 3,
            retryDelayMs = 300L,
            sleep = { delays.add(it) },
            attempt = {
                calls++
                VoxDeckScreenText.Result.Failed("Couldn't capture the game screen.")
            },
        )
        assertEquals(VoxDeckScreenText.Result.Failed("Couldn't capture the game screen."), result)
        assertEquals(3, calls)
        assertEquals(listOf(300L, 300L), delays)
    }

    @Test
    fun `no lines then a failed capture still reports no text after all attempts`() = runBlocking {
        var calls = 0
        val result = VoxDeckScreenText.readWithRetries(
            source = "pixelcopy",
            maxAttempts = 2,
            retryDelayMs = 0L,
            sleep = {},
            attempt = {
                calls++
                if (calls == 1) {
                    VoxDeckScreenText.Result.Text(emptyList())
                } else {
                    VoxDeckScreenText.Result.Failed("Couldn't capture the game screen.")
                }
            },
        )
        assertEquals(VoxDeckScreenText.Result.Text(emptyList()), result)
        assertEquals(2, calls)
    }
}

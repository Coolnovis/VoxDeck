package app.gamenative.accessibility.ocr

import androidx.test.core.app.ApplicationProvider
import com.winlator.widget.XServerView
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
}

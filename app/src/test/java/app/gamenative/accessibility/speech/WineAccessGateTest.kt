package app.gamenative.accessibility.speech

import com.winlator.container.Container
import com.winlator.container.ContainerData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WineAccessGateTest {

    @Test
    fun `an unsaved container defaults to Wine Access on`() {
        val container = Container("CUSTOM_GAME_unsaved")
        assertTrue(WineAccessGate.isEnabled(container))
        assertTrue(ContainerData().useWineAccess)
    }

    @Test
    fun `a container whose id path and game name mention Hearthstone still defaults to on`() {
        val container = Container("CUSTOM_GAME_hearthstone").apply {
            name = "Hearthstone"
            drives = "A:/storage/emulated/0/Hearthstone"
            executablePath = "Hearthstone.exe"
        }
        assertTrue(WineAccessGate.isEnabled(container))
    }

    @Test
    fun `saved on and saved off both win over the default`() {
        val on = Container("CUSTOM_GAME_hearthstone").apply {
            name = "Hearthstone"
            putExtra(WineAccessGate.EXTRA_USE_WINE_ACCESS, "true")
        }
        val off = Container("CUSTOM_GAME_audio").apply {
            name = "Audio game"
            putExtra(WineAccessGate.EXTRA_USE_WINE_ACCESS, "false")
        }
        assertTrue(WineAccessGate.isEnabled(on))
        assertFalse(WineAccessGate.isEnabled(off))
    }

    @Test
    fun `spoken setup progress is on by default and a saved off wins`() {
        val container = Container("CUSTOM_GAME_unsaved")
        assertTrue(WineAccessGate.speaksProgress(container))
        assertTrue(ContainerData().speakSetupProgress)
        container.putExtra(WineAccessGate.EXTRA_SPEAK_PROGRESS, "false")
        assertFalse(WineAccessGate.speaksProgress(container))
        container.putExtra(WineAccessGate.EXTRA_SPEAK_PROGRESS, "true")
        assertTrue(WineAccessGate.speaksProgress(container))
    }

    @Test
    fun `an old saved speakSetupProgress value does not turn the new speech default off`() {
        val container = Container("CUSTOM_GAME_upgraded").apply {
            putExtra("speakSetupProgress", "false")
        }
        assertTrue(WineAccessGate.speaksProgress(container))
    }
}

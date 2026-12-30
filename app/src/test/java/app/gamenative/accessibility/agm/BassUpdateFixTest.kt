package app.gamenative.accessibility.agm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BassUpdateFixTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun asset(path: String) = File("src/main/assets/$path").readBytes()

    private fun recipe(bassUpdateRetry: Boolean) = AudiogameRecipe(
        id = "test-game",
        name = "Test Game",
        installType = "zip",
        downloads = listOf("https://example.com/game.zip"),
        launcherExe = "game.exe",
        silentArgs = "",
        winVer = "win10",
        wineArch = "win64",
        winetricks = emptyList(),
        usesSapi = false,
        usesTolkOrNvda = false,
        notes = "",
        bassUpdateRetry = bassUpdateRetry,
    )

    @Test
    fun `bass update shim is a 64-bit PE DLL`() {
        val shim = File("src/main/assets/voxdeck/bass-fix/x64/bass.dll")
        assertTrue("Expected ${shim.absolutePath}", shim.isFile)
        assertEquals(true, AudiogameInstaller.isPe64Bit(shim))
    }

    @Test
    fun `installer applies shim only when the recipe opts in`() {
        val dir = Files.createTempDirectory("voxdeck-bass-install").toFile()
        try {
            val bassDir = File(dir, "_internal/sound_lib/lib/x64").apply { mkdirs() }
            // Any real 64-bit PE stands in for the game's own bass.dll here.
            val original = asset("voxdeck/speech-bridge/x64/Tolk.dll")
            val wrapper = asset("voxdeck/bass-fix/x64/bass.dll")
            val bass = File(bassDir, "bass.dll").apply { writeBytes(original) }

            assertEquals(0, AudiogameInstaller.applyRecipeAudioFix(context, dir, recipe(bassUpdateRetry = false)))
            assertTrue(bass.readBytes().contentEquals(original))
            assertFalse(File(bassDir, "bass_real.dll").exists())

            assertEquals(1, AudiogameInstaller.applyRecipeAudioFix(context, dir, recipe(bassUpdateRetry = true)))
            assertTrue(bass.readBytes().contentEquals(wrapper))
            assertTrue(File(bassDir, "bass_real.dll").readBytes().contentEquals(original))

            // The installer path stays idempotent and keeps the same backup.
            assertEquals(0, AudiogameInstaller.applyRecipeAudioFix(context, dir, recipe(bassUpdateRetry = true)))
            assertTrue(bass.readBytes().contentEquals(wrapper))
            assertTrue(File(bassDir, "bass_real.dll").readBytes().contentEquals(original))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `launch preparation does not touch the game bass dll`() {
        val gameDir = File(context.filesDir, "VoxDeck/Audiogames/rs-games")
        val bassDir = File(gameDir, "_internal/sound_lib/lib/x64").apply { mkdirs() }
        try {
            val original = asset("voxdeck/speech-bridge/x64/Tolk.dll")
            val bass = File(bassDir, "bass.dll").apply { writeBytes(original) }
            val container = mockk<Container>(relaxed = true)
            every { container.drives } returns "A:${gameDir.absolutePath}"

            // rs-games is a ZIP recipe. The launch path must not patch bass.dll; install does that.
            assertNull(AudiogameSetupRunner.prepareLaunch(context, container))
            assertTrue(bass.readBytes().contentEquals(original))
            assertFalse(File(bassDir, "bass_real.dll").exists())
        } finally {
            gameDir.deleteRecursively()
        }
    }

    @Test
    fun `patch keeps the game bass dll as bass_real and is idempotent`() {
        val dir = Files.createTempDirectory("voxdeck-bass-fix").toFile()
        try {
            val bassDir = File(dir, "_internal/sound_lib/lib/x64").apply { mkdirs() }
            // Any real 64-bit PE stands in for the game's own bass.dll here.
            val original = asset("voxdeck/speech-bridge/x64/Tolk.dll")
            val wrapper = asset("voxdeck/bass-fix/x64/bass.dll")
            val bass = File(bassDir, "bass.dll").apply { writeBytes(original) }

            assertTrue(AudiogameInstaller.patchBassUpdateDllFile(bass, wrapper))
            assertTrue(bass.readBytes().contentEquals(wrapper))
            assertTrue(File(bassDir, "bass_real.dll").readBytes().contentEquals(original))

            assertFalse(AudiogameInstaller.patchBassUpdateDllFile(bass, wrapper))
            assertTrue(bass.readBytes().contentEquals(wrapper))
            assertTrue(File(bassDir, "bass_real.dll").readBytes().contentEquals(original))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `patch skips a 32-bit bass dll`() {
        val dir = Files.createTempDirectory("voxdeck-bass-fix32").toFile()
        try {
            val bassDir = File(dir, "sound_lib/lib/x64").apply { mkdirs() }
            val original32 = asset("voxdeck/speech-bridge/x86/Tolk.dll")
            val wrapper = asset("voxdeck/bass-fix/x64/bass.dll")
            val bass = File(bassDir, "bass.dll").apply { writeBytes(original32) }

            assertFalse(AudiogameInstaller.patchBassUpdateDllFile(bass, wrapper))
            assertTrue(bass.readBytes().contentEquals(original32))
            assertFalse(File(bassDir, "bass_real.dll").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}

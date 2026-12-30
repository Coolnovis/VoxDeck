package app.gamenative.accessibility.agm

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BassUpdateFixTest {

    private fun asset(path: String) = File("src/main/assets/$path").readBytes()

    @Test
    fun `bass update shim is a 64-bit PE DLL`() {
        val shim = File("src/main/assets/voxdeck/bass-fix/x64/bass.dll")
        assertTrue("Expected ${shim.absolutePath}", shim.isFile)
        assertEquals(true, AudiogameInstaller.isPe64Bit(shim))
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

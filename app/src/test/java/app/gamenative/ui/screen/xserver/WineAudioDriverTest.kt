package app.gamenative.ui.screen.xserver

import app.gamenative.ui.screen.support.WineRegistryText
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WineAudioDriverTest {

    private val header = "WINE REGISTRY Version 2\n;; All keys relative to REGISTRY\\\\User\\\\S-1-5-21-0-0-0-1000\n\n#arch=win64\n\n"

    private fun tempUserReg(content: String): File {
        val dir = Files.createTempDirectory("voxdeck-wine-audio").toFile()
        return File(dir, "user.reg").apply { writeText(content, Charsets.ISO_8859_1) }
    }

    @Test
    fun `maps container drivers to wine registry values`() {
        assertEquals("alsa", WineAudioDriver.registryValue("alsa"))
        assertEquals("pulse", WineAudioDriver.registryValue("pulseaudio"))
        assertEquals("", WineAudioDriver.registryValue("disabled"))
        assertNull(WineAudioDriver.registryValue("unknown"))
    }

    @Test
    fun `writes missing driver section and is idempotent`() {
        val file = tempUserReg(header)
        try {
            assertTrue(WineAudioDriver.syncRegistry(file, "alsa", 1234L))
            val text = file.readText(Charsets.ISO_8859_1)
            assertTrue(text.contains("[Software\\\\Wine\\\\Drivers]"))
            val raw = WineRegistryText.read(text, WineAudioDriver.REGISTRY_KEY, listOf("Audio"))["Audio"]
            assertEquals("sz:alsa", raw?.let(WineRegistryText::canonical))

            assertFalse(WineAudioDriver.syncRegistry(file, "alsa", 5678L))
            assertEquals(text, file.readText(Charsets.ISO_8859_1))
        } finally {
            file.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `replaces existing driver value when the container changes driver`() {
        val existing = header +
            "[Software\\\\Wine\\\\Drivers] 1234\n" +
            "#time=1dbeb2f9e1d3dfa\n" +
            "\"Audio\"=\"pulse\"\n\n"
        val file = tempUserReg(existing)
        try {
            assertTrue(WineAudioDriver.syncRegistry(file, "alsa", 2345L))
            var text = file.readText(Charsets.ISO_8859_1)
            assertEquals(
                "sz:alsa",
                WineRegistryText.read(text, WineAudioDriver.REGISTRY_KEY, listOf("Audio"))["Audio"]?.let(WineRegistryText::canonical),
            )
            assertFalse(text.contains("\"Audio\"=\"pulse\""))

            assertTrue(WineAudioDriver.syncRegistry(file, "pulseaudio", 3456L))
            text = file.readText(Charsets.ISO_8859_1)
            assertEquals(
                "sz:pulse",
                WineRegistryText.read(text, WineAudioDriver.REGISTRY_KEY, listOf("Audio"))["Audio"]?.let(WineRegistryText::canonical),
            )

            assertTrue(WineAudioDriver.syncRegistry(file, "disabled", 4567L))
            text = file.readText(Charsets.ISO_8859_1)
            assertEquals(
                "sz:",
                WineRegistryText.read(text, WineAudioDriver.REGISTRY_KEY, listOf("Audio"))["Audio"]?.let(WineRegistryText::canonical),
            )
        } finally {
            file.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `unknown driver leaves the registry file untouched`() {
        val file = tempUserReg(header)
        try {
            assertFalse(WineAudioDriver.syncRegistry(file, "unknown"))
            assertEquals(header, file.readText(Charsets.ISO_8859_1))
        } finally {
            file.parentFile.deleteRecursively()
        }
    }
}

package app.gamenative.accessibility.jvpa

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaBiosTest {

    @Test
    fun biosSpecsCoverAllPlayStationJvpaPackages() {
        for (id in listOf("ffcollection", "dragonball", "tekken", "digimon", "monkey", "r2r")) {
            assertTrue("Missing BIOS spec for $id", JvpaBiosSpecs.forGame(id) != null)
        }
        assertEquals(null, JvpaBiosSpecs.forGame("fireemblem"))
        assertEquals(setOf(JvpaBiosConsole.PS1, JvpaBiosConsole.PS2), JvpaBiosSpecs.forGame("ffcollection")!!.consoles)
        assertEquals(setOf(JvpaBiosConsole.PS2), JvpaBiosSpecs.forGame("monkey")!!.consoles)
        assertEquals(setOf(JvpaBiosConsole.PS2), JvpaBiosSpecs.forGame("r2r")!!.consoles)
    }

    @Test
    fun ps2BiosRoutesToSystemPcsx2BiosSubdirectory() {
        val gameFolder = createTempDir("jvpa-ps2-bios-test")
        try {
            val spec = JvpaBiosSpecs.forGame("r2r")!!
            val fakePs2Bytes = ByteArray(4 * 1024 * 1024) { 0x42 }
            val result = JvpaBios.placeBios(spec, gameFolder, "SCPH-70012_BIOS_V12_USA_200.bin") {
                ByteArrayInputStream(fakePs2Bytes)
            } as JvpaBiosPlacement.Placed

            assertEquals(JvpaBiosConsole.PS2, result.console)
            assertTrue(result.recognized)
            assertEquals("system/pcsx2/bios/SCPH-70012_BIOS_V12_USA_200.bin", result.targetRelativePath)
            assertTrue(File(gameFolder, "system/pcsx2/bios/SCPH-70012_BIOS_V12_USA_200.bin").isFile)
            assertEquals(listOf("SCPH-70012_BIOS_V12_USA_200.bin"), JvpaBios.presentPs2Bios(gameFolder))
            assertTrue(JvpaBios.statusSummary(gameFolder, spec).contains("PS2 BIOS ready"))
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun ps1BiosRoutesToSystemAndSupportsZipExtraction() {
        val gameFolder = createTempDir("jvpa-ps1-bios-test")
        try {
            val spec = JvpaBiosSpecs.forGame("tekken")!!
            val fake512k = ByteArray(512 * 1024) { 0x11 }
            val zipOut = ByteArrayOutputStream()
            ZipOutputStream(zipOut).use { zos ->
                zos.putNextEntry(ZipEntry("readme.txt"))
                zos.write("not a bios".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("scph5501.bin"))
                zos.write(fake512k)
                zos.closeEntry()
            }

            val result = JvpaBios.placeBios(spec, gameFolder, "Sony_PS1_BIOS.zip") {
                ByteArrayInputStream(zipOut.toByteArray())
            } as JvpaBiosPlacement.Placed

            assertEquals(JvpaBiosConsole.PS1, result.console)
            assertEquals("system/scph5501.bin", result.targetRelativePath)
            assertTrue(File(gameFolder, "system/scph5501.bin").isFile)
            assertEquals(listOf("scph5501.bin"), JvpaBios.presentPs1Bios(gameFolder))
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun unrelatedSmallFileIsRejectedForBiosImport() {
        val gameFolder = createTempDir("jvpa-bios-reject-test")
        try {
            val spec = JvpaBiosSpecs.forGame("monkey")!!
            val result = JvpaBios.placeBios(spec, gameFolder, "notes.txt") {
                ByteArrayInputStream("hello world".toByteArray())
            }
            assertTrue(result is JvpaBiosPlacement.Rejected)
        } finally {
            gameFolder.deleteRecursively()
        }
    }
}

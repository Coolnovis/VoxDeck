package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DxvkManifestEntryTest {
    @Test
    fun `manifest has the gplasync 3_2_1_1 entry after 2_7_1`() {
        val workingDir = File(System.getProperty("user.dir"))
        val manifestFile = listOf(
            File(workingDir, "manifest.json"),
            File(workingDir.parentFile, "manifest.json"),
        ).firstOrNull { it.exists() }
        assertNotNull("manifest.json not found from ${workingDir.absolutePath}", manifestFile)

        val manifest = ManifestRepository.parseManifest(manifestFile!!.readText())
        assertNotNull("Failed to parse manifest.json", manifest)

        val entries = manifest!!.items[ManifestContentTypes.DXVK].orEmpty()
        val entry = entries.firstOrNull { it.id == "3.2.1-1-gplasync-0" }
        assertNotNull("DXVK-GPLASYNC 3.2.1-1 manifest entry is missing", entry)
        assertEquals("DXVK-GPLASYNC 3.2.1-1", entry!!.name)
        assertEquals(
            "https://github.com/Arihany/WinlatorWCPHub/releases/download/DXVK-GPLASYNC/dxvk-gplasync-3.2.1-1.wcp",
            entry.url,
        )
        assertEquals("bionic", entry.variant)

        val ids = entries.map { it.id }
        assertTrue(
            "DXVK 2.7.1 must stay the first gplasync entry, before 3.2.1",
            ids.indexOf("2.7.1-1-gplasync-0") in 0 until ids.indexOf("3.2.1-1-gplasync-0"),
        )
    }
}

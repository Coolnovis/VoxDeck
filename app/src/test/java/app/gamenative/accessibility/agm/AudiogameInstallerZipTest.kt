package app.gamenative.accessibility.agm

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiogameInstallerZipTest {

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun filesUnder(dir: File): Set<String> =
        dir.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(dir).path.replace(File.separatorChar, '/') }
            .toSet()

    private fun createZip(file: File, entries: List<Pair<String, String>>) {
        ZipOutputStream(file.outputStream()).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/") && !name.endsWith("\\")) {
                    zos.write(content.toByteArray(Charsets.UTF_8))
                }
                zos.closeEntry()
            }
        }
    }

    @Test
    fun `extracts entries with backslash and mixed separators`() {
        val root = tempDir("voxdeck-zip-mixed")
        try {
            val zip = File(root, "rsg-windows-x86_64.zip")
            val target = File(root, "rs-games")
            createZip(
                zip,
                listOf(
                    "_internal\\" to "",
                    "_internal\\data/config.txt" to "mixed",
                    "top\\sub\\deep\\file.txt" to "backslash",
                    "plain\\root.txt" to "root",
                    "slash/dir/file.txt" to "slash",
                ),
            )

            AudiogameInstaller.extractZipSafely(zip, target)

            assertEquals("mixed", File(target, "_internal/data/config.txt").readText())
            assertEquals("backslash", File(target, "top/sub/deep/file.txt").readText())
            assertEquals("root", File(target, "plain/root.txt").readText())
            assertEquals("slash", File(target, "slash/dir/file.txt").readText())
            assertTrue(File(target, "_internal").isDirectory)
            assertFalse(File(target, "_internal\\data/config.txt").exists())
            assertFalse(File(target, "plain\\root.txt").exists())
            assertEquals(
                setOf(
                    "_internal/data/config.txt",
                    "top/sub/deep/file.txt",
                    "plain/root.txt",
                    "slash/dir/file.txt",
                ),
                filesUnder(target),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects parent directory traversal after normalising`() {
        val root = tempDir("voxdeck-zip-traversal")
        try {
            val zip = File(root, "evil.zip")
            val target = File(root, "game")
            createZip(
                zip,
                listOf(
                    "..\\escape.txt" to "escape",
                    "../second-escape.txt" to "escape",
                    "nested/../../escape.txt" to "escape",
                    "safe/../inside.txt" to "inside",
                ),
            )

            AudiogameInstaller.extractZipSafely(zip, target)

            assertFalse(File(root, "escape.txt").exists())
            assertFalse(File(root, "second-escape.txt").exists())
            assertEquals("inside", File(target, "inside.txt").readText())
            assertEquals(setOf("inside.txt"), filesUnder(target))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects absolute path entries`() {
        val root = tempDir("voxdeck-zip-absolute")
        try {
            val zip = File(root, "evil.zip")
            val target = File(root, "game")
            val outside = File(root, "outside.txt")
            createZip(
                zip,
                listOf(
                    outside.absolutePath to "outside",
                    "C:\\windows\\system32\\drive-absolute.txt" to "drive",
                    "\\root-absolute.txt" to "root",
                    "safe/file.txt" to "safe",
                ),
            )

            AudiogameInstaller.extractZipSafely(zip, target)

            assertFalse(File(root, "outside.txt").exists())
            assertFalse(File(target, "windows/system32/drive-absolute.txt").exists())
            assertFalse(File(target, "root-absolute.txt").exists())
            assertEquals("safe", File(target, "safe/file.txt").readText())
            assertEquals(setOf("safe/file.txt"), filesUnder(target))
        } finally {
            root.deleteRecursively()
        }
    }
}

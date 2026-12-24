package app.gamenative.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SteamDiskExeFallbackTest {

    private fun installDir(vararg files: String): File {
        val root = java.nio.file.Files.createTempDirectory("steam-disk-exe").toFile()
        for (rel in files) {
            val f = File(root, rel)
            f.parentFile?.mkdirs()
            f.writeBytes(ByteArray(2048))
        }
        return root
    }

    @Test
    fun `root level game exe wins over helpers`() {
        val root = installDir(
            "Skullgirls.exe",
            "unins000.exe",
            "redist/vcredist_x64.exe",
        )
        assertEquals("Skullgirls.exe", SteamService.pickExeFromDisk(root, "skullgirls"))
    }

    @Test
    fun `small renpy style launcher at root is found`() {
        val root = installDir(
            "TormentHexus.exe",
            "lib/windows-x86_64/TormentHexus.exe",
        )
        assertEquals("TormentHexus.exe", SteamService.pickExeFromDisk(root, "torment hexus"))
    }

    @Test
    fun `unreal shipping binary in binaries folder wins`() {
        val root = installDir(
            "Game.exe",
            "Engine/Binaries/Win64/Game-Win64-Shipping.exe",
        )
        assertEquals(
            "Engine/Binaries/Win64/Game-Win64-Shipping.exe",
            SteamService.pickExeFromDisk(root, "game"),
        )
    }

    @Test
    fun `folder with only an uninstaller has no game exe`() {
        val root = installDir("unins000.exe", "data/file.dat")
        assertNull(SteamService.pickExeFromDisk(root, "game"))
    }

    @Test
    fun `missing folder yields null`() {
        assertNull(SteamService.pickExeFromDisk(File("/nonexistent/voxdeck-test"), "game"))
    }
}

package app.gamenative.accessibility.agm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudiogameInstallerExtractionTargetTest {

    private fun recipe(
        winetricks: List<String>,
        installType: String = "installer_exe",
    ) = AudiogameRecipe(
        id = "test-game",
        name = "Test Game",
        installType = installType,
        downloads = listOf("https://example.com/setup.exe"),
        launcherExe = "c:\\game\\play.exe",
        silentArgs = "",
        winVer = "win7",
        wineArch = "win64",
        winetricks = winetricks,
        usesSapi = false,
        usesTolkOrNvda = false,
        notes = "",
    )

    @Test
    fun `bk3 recipe unpacks into the nyanchangame bk3 folder`() {
        val bk3 = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/nyanchangame/bk3",
            ),
        )
        assertEquals("nyanchangame/bk3", AudiogameInstaller.sevenZExtractionTarget(bk3))
    }

    @Test
    fun `light battles recipe keeps its spaced folder names`() {
        val lightBattles = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/Program", "Files/Light", "Battles",
            ),
        )
        assertEquals(
            "Program Files/Light Battles",
            AudiogameInstaller.sevenZExtractionTarget(lightBattles),
        )
    }

    @Test
    fun `plain winetricks verbs are not an extraction`() {
        assertNull(AudiogameInstaller.sevenZExtractionTarget(recipe(listOf("vb6run", "dx8vb", "quartz"))))
        assertNull(AudiogameInstaller.sevenZExtractionTarget(recipe(listOf("wine", "/silent"))))
        assertNull(AudiogameInstaller.sevenZExtractionTarget(recipe(emptyList())))
    }

    @Test
    fun `archive type recipes are left to the archive path`() {
        // Bop It Emulator's recipe also names a 7z extraction, but its download is a
        // .7z archive handled by the archive branch, password and all.
        val bopIt = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/Program", "Files/Bop", "It", "-pBopIt",
            ),
            installType = "7z",
        )
        assertNull(AudiogameInstaller.sevenZExtractionTarget(bopIt))
    }

    @Test
    fun `a password switch ends the destination path`() {
        val withPassword = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/Program", "Files/Tomb", "Hunter", "-ptombhunter",
            ),
        )
        assertEquals(
            "Program Files/Tomb Hunter",
            AudiogameInstaller.sevenZExtractionTarget(withPassword),
        )
    }

    @Test
    fun `an archive argument ends the destination path`() {
        val withArchive = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/nyanchangame/", "breakout.7z",
            ),
        )
        assertEquals("nyanchangame", AudiogameInstaller.sevenZExtractionTarget(withArchive))
    }

    @Test
    fun `paths escaping drive_c are refused`() {
        val evil = recipe(
            listOf("7z", "x", "-o\"\$WINEPREFIX/drive_c/../evil"),
        )
        assertNull(AudiogameInstaller.sevenZExtractionTarget(evil))
    }
}

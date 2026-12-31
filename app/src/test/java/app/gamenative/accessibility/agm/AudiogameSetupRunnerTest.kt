package app.gamenative.accessibility.agm

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiogameSetupRunnerTest {

    private fun recipe(silentArgs: String) = AudiogameRecipe(
        id = "test-installer",
        name = "Test Installer",
        installType = "installer_exe",
        downloads = listOf("https://example.com/setup.exe"),
        launcherExe = "c:\\Program Files\\Test\\game.exe",
        silentArgs = silentArgs,
        winVer = "win10",
        wineArch = "win64",
        winetricks = emptyList(),
        usesSapi = false,
        usesTolkOrNvda = false,
        notes = "",
    )

    private fun installer(marker: String): File {
        val dir = Files.createTempDirectory("voxdeck-setup-runner").toFile()
        val file = File(dir, "setup.exe")
        file.writeBytes("MZ${marker}".toByteArray(Charsets.ISO_8859_1))
        return file
    }

    @Test
    fun `inno installer keeps the fully silent switches`() {
        val installer = installer(" Inno Setup Setup Data")
        try {
            assertEquals(
                "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-",
                AudiogameSetupRunner.silentArgsFor(recipe(""), installer),
            )
            assertEquals(AudiogameSetupRunner.InstallerKind.INNO, AudiogameSetupRunner.detectInstallerKind(installer))
        } finally {
            installer.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `nsis installer without recipe switches gets S`() {
        val installer = installer(" Nullsoft Install System")
        try {
            assertEquals("/S", AudiogameSetupRunner.silentArgsFor(recipe(""), installer))
            assertEquals(AudiogameSetupRunner.InstallerKind.NSIS, AudiogameSetupRunner.detectInstallerKind(installer))
        } finally {
            installer.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `unknown installer without switches runs interactively`() {
        val installer = installer(" plain executable")
        try {
            assertNull(AudiogameSetupRunner.silentArgsFor(recipe(""), installer))
            assertEquals(AudiogameSetupRunner.InstallerKind.UNKNOWN, AudiogameSetupRunner.detectInstallerKind(installer))
        } finally {
            installer.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `first launch tries silent install and is not a fallback`() {
        val silent = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-"
        assertFalse(AudiogameSetupRunner.shouldFallbackToInteractiveInstall(silent, "", markerExists = false))
        assertFalse(AudiogameSetupRunner.shouldFallbackToInteractiveInstall("", "", markerExists = false))
        assertFalse(AudiogameSetupRunner.shouldFallbackToInteractiveInstall("", "/S", markerExists = false))
    }

    @Test
    fun `failed silent install falls back to the normal installer and stays interactive`() {
        val silent = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-"
        // Marker written by the original silent attempt.
        assertTrue(AudiogameSetupRunner.shouldFallbackToInteractiveInstall(silent, "", markerExists = true))
        // Containers already saved by the old runner carry the silent args but no marker.
        assertTrue(AudiogameSetupRunner.shouldFallbackToInteractiveInstall(silent, " $silent ", markerExists = false))
        // After the fallback clears the args, a cancelled wizard opens normally again.
        assertTrue(AudiogameSetupRunner.shouldFallbackToInteractiveInstall(silent, "", markerExists = true))
    }

    @Test
    fun `silent attempt marker lives in the game folder`() {
        val dir = Files.createTempDirectory("voxdeck-setup-marker").toFile()
        try {
            assertEquals(
                File(dir, ".voxdeck-silent-attempted"),
                AudiogameSetupRunner.silentAttemptMarker(dir),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun writeExe(file: File): File {
        file.parentFile?.mkdirs()
        file.writeBytes("MZ".toByteArray(Charsets.ISO_8859_1))
        return file
    }

    @Test
    fun `finds installed launcher in Program Files x86 with another folder spelling`() {
        val root = tempDir("voxdeck-prefix")
        try {
            val driveC = File(root, "drive_c").apply { mkdirs() }
            val installed = writeExe(File(driveC, "Program Files (x86)/Example_Game/example.exe"))
            writeExe(File(driveC, "Program Files/Other/example.exe"))
            val installer = writeExe(File(root, "A/setup.exe"))
            val found = AudiogameSetupRunner.findInstalledLauncher(
                driveC,
                "c:\\Program Files\\Example Game\\example.exe",
                listOf("Example Game", "example-game"),
                installer,
            )
            assertEquals(installed.canonicalFile, found?.canonicalFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `finds installed launcher on the exact recipe path ignoring case`() {
        val root = tempDir("voxdeck-prefix-exact")
        try {
            val driveC = File(root, "drive_c").apply { mkdirs() }
            val installed = writeExe(File(driveC, "Program Files/My Game/game.exe"))
            val found = AudiogameSetupRunner.findInstalledLauncher(
                driveC,
                "C:\\program files\\MY GAME\\GAME.EXE",
            )
            assertEquals(installed.canonicalFile, found?.canonicalFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `installed launcher search ignores the installer and missing games`() {
        val root = tempDir("voxdeck-prefix-missing")
        try {
            val driveC = File(root, "drive_c").apply { mkdirs() }
            val installer = writeExe(File(driveC, "Program Files/My Game/game.exe"))
            assertNull(AudiogameSetupRunner.findInstalledLauncher(driveC, "c:\\Program Files\\My Game\\game.exe", installer = installer))
            assertNull(AudiogameSetupRunner.findInstalledLauncher(driveC, "c:\\Program Files\\My Game\\missing.exe"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `launcher hint is not written for an installer executable`() {
        val dir = tempDir("voxdeck-hint-installer")
        try {
            writeExe(File(dir, "setup.exe"))
            assertNull(AudiogameInstaller.resolveLauncherRelativePath(dir, recipe("")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `stale installer hint is removed when the game is installed in the prefix`() {
        val root = tempDir("voxdeck-hint-stale")
        try {
            val gameDir = File(root, "Audiogames/test-installer").apply { mkdirs() }
            writeExe(File(gameDir, "setup.exe"))
            val hint = File(gameDir, AudiogameInstaller.LAUNCHER_HINT_FILE).apply { writeText("setup.exe") }
            val installed = writeExe(File(root, "drive_c/Program Files (x86)/Test Game/game.exe"))
            val result = AudiogameInstaller.updateLauncherHintAfterInstall(gameDir, recipe(""), installed)
            assertNull(result)
            assertFalse(hint.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `launcher hint points at the game when it is installed in the game folder`() {
        val root = tempDir("voxdeck-hint-inside")
        try {
            val gameDir = File(root, "Audiogames/test-installer").apply { mkdirs() }
            val installed = writeExe(File(gameDir, "bin/game.exe"))
            val result = AudiogameInstaller.updateLauncherHintAfterInstall(gameDir, recipe(""), installed)
            assertEquals("bin/game.exe", result)
            assertEquals(
                "bin/game.exe",
                File(gameDir, AudiogameInstaller.LAUNCHER_HINT_FILE).readText(),
            )
        } finally {
            root.deleteRecursively()
        }
    }
}

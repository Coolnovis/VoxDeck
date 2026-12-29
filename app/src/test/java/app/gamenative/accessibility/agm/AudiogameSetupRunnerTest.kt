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
}

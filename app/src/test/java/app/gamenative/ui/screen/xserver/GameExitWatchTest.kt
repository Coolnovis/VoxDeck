package app.gamenative.ui.screen.xserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameExitWatchTest {

    private val cityWithWineAccessHelpers = listOf(
        "wineserver",
        "services.exe",
        "winedevice.exe",
        "plugplay.exe",
        "rpcss.exe",
        "svchost.exe",
        "tabtip.exe",
        "winhandler.exe",
        "explorer.exe",
        "C:\\voxdeck\\wine-access\\android-wine-access.exe",
        "C:\\voxdeck\\wine-access\\wine-access-menu-host32.exe",
    )

    @Test
    fun exitCompletesWhenGameIsGoneAndWineAccessHelpersRemain() {
        assertTrue(isGameExitComplete(
            cityWithWineAccessHelpers,
            "C:\\Program Files (x86)\\City_Of_Division\\cityofdivision.exe",
        ))
    }

    @Test
    fun sessionStaysOpenWhileGameProcessRuns() {
        val names = cityWithWineAccessHelpers + "cityofdivision.exe"
        assertFalse(isGameExitComplete(
            names,
            "C:\\Program Files (x86)\\City_Of_Division\\cityofdivision.exe",
        ))
    }

    @Test
    fun launcherHandoffKeepsSessionOpenForDifferentlyNamedGame() {
        val names = cityWithWineAccessHelpers + "actualgame.exe"
        assertFalse(isGameExitComplete(names, "launcher.exe"))
    }

    @Test
    fun targetMatchIgnoresCaseAndPath() {
        val game = "C:\\Program Files (x86)\\Hearthstone\\Hearthstone.exe"
        assertFalse(isGameExitComplete(cityWithWineAccessHelpers + game, "Hearthstone.exe"))
        assertTrue(isGameExitComplete(cityWithWineAccessHelpers, "Hearthstone.exe"))
    }

    @Test
    fun blankTargetNeverCompletes() {
        assertFalse(isGameExitComplete(cityWithWineAccessHelpers, ""))
    }

    @Test
    fun silentInstallerIsSeenByLoaderOrInnoTempProcess() {
        assertTrue(silentInstallerHasStarted(cityWithWineAccessHelpers + "cod_setup.exe", "C:\\cod_setup.exe"))
        assertTrue(silentInstallerHasStarted(cityWithWineAccessHelpers + "COD_SETUP.TMP", "cod_setup.exe"))
        assertFalse(silentInstallerHasStarted(cityWithWineAccessHelpers + "unrelated.exe", "cod_setup.exe"))
        assertFalse(silentInstallerHasStarted(cityWithWineAccessHelpers, ""))
    }

    @Test
    fun silentInstallerExitWaitsForLoaderAndTempProcessToEnd() {
        val setup = "C:\\cod_setup.exe"
        assertFalse(isSilentInstallerExitComplete(cityWithWineAccessHelpers + "cod_setup.exe", setup))
        assertFalse(isSilentInstallerExitComplete(cityWithWineAccessHelpers + "cod_setup.tmp", setup))
        // The launcher screen no longer sticks while unrelated Wine/TApplication helpers stay alive.
        assertTrue(isSilentInstallerExitComplete(cityWithWineAccessHelpers + "other-helper.exe", setup))
    }
}

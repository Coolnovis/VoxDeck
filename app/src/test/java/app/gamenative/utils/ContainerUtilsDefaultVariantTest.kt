package app.gamenative.utils

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.gamenative.PrefManager
import app.gamenative.mali.MaliVenus
import com.winlator.container.Container
import com.winlator.container.ContainerData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// the runtime choice is per game: an html5 global default would make every new container webview, with no
// wine prefix for XServer to boot.
@RunWith(RobolectricTestRunner::class)
class ContainerUtilsDefaultVariantTest {

    @Test
    fun setDefaultContainerData_rejectsHtml5Variant() {
        installFakePrefManager(FakeDataStore()).use {
            ContainerUtils.setDefaultContainerData(
                ContainerData(containerVariant = Container.GLIBC, screenSize = "1280x720"),
            )
            awaitUntil { PrefManager.screenSize == "1280x720" }

            ContainerUtils.setDefaultContainerData(
                ContainerData(containerVariant = Container.CONTAINER_VARIANT_HTML5, screenSize = "640x480"),
            )
            // writes land in order, so once this marker is visible the rejected save had its chance too.
            ContainerUtils.setDefaultContainerData(
                ContainerData(containerVariant = Container.GLIBC, screenSize = "1280x720", envVars = "MARK=1"),
            )
            awaitUntil { PrefManager.envVars == "MARK=1" }

            assertEquals(Container.GLIBC, PrefManager.containerVariant)
            assertEquals("1280x720", PrefManager.screenSize)
        }
    }

    @Test
    fun setDefaultContainerData_savesMaliVenusSwitchTriState() {
        installFakePrefManager(FakeDataStore()).use {
            // Unset default is auto: nothing stored, and the default data reads back auto.
            assertEquals("", PrefManager.maliVenus)
            assertNull(ContainerUtils.getDefaultContainerData().maliVenus)

            // Off picked in the default config dialog survives: the pref stores "0" and the next
            // read is explicit off, so new containers and resets get explicit off too.
            ContainerUtils.setDefaultContainerData(ContainerData(containerVariant = Container.GLIBC, maliVenus = false))
            awaitUntil { PrefManager.maliVenus == "0" }
            assertEquals(false, ContainerUtils.getDefaultContainerData().maliVenus)

            // On stores "1".
            ContainerUtils.setDefaultContainerData(ContainerData(containerVariant = Container.GLIBC, maliVenus = true))
            awaitUntil { PrefManager.maliVenus == "1" }
            assertEquals(true, ContainerUtils.getDefaultContainerData().maliVenus)

            // Auto clears the pref back to unset.
            ContainerUtils.setDefaultContainerData(ContainerData(containerVariant = Container.GLIBC, maliVenus = null))
            awaitUntil { PrefManager.maliVenus == "" }
            assertNull(ContainerUtils.getDefaultContainerData().maliVenus)
        }
    }

    @Test
    fun resetToDefaults_writesMaliVenusOnlyForAnExplicitDefault() {
        installFakePrefManager(FakeDataStore()).use {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dir = File.createTempFile("container_reset_", null).apply { delete(); mkdirs() }
            val container = Container("STEAM_123456").apply { setRootDir(dir) }
            File(dir, ".wine").mkdirs()
            File(dir, ".wine/user.reg").writeText("REGEDIT4\n")

            // Default is auto: a reset leaves the maliVenus extra unset.
            ContainerUtils.applyToContainer(context, container, ContainerUtils.getDefaultContainerData(), saveToDisk = false)
            assertNull(MaliVenus.state(container))
            assertEquals("", container.getExtra(MaliVenus.EXTRA, ""))

            // Venus off in the default config dialog: a reset writes explicit "0", so the spoken
            // launch status says Venus is off instead of saying it is active.
            ContainerUtils.setDefaultContainerData(ContainerData(containerVariant = Container.GLIBC, maliVenus = false))
            awaitUntil { PrefManager.maliVenus == "0" }
            ContainerUtils.applyToContainer(context, container, ContainerUtils.getDefaultContainerData(), saveToDisk = false)
            assertEquals("0", container.getExtra(MaliVenus.EXTRA, ""))
            assertEquals(false, MaliVenus.state(container))
        }
    }
}

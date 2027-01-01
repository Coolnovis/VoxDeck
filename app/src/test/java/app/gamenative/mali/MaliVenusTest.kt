package app.gamenative.mali

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MaliVenusTest {
    @Test
    fun `mali renderers are detected by brand`() {
        assertTrue(MaliVenus.isMaliRenderer("Mali-G715"))
        assertTrue(MaliVenus.isMaliRenderer("Mali-G715-Immortalis MC11"))
        assertTrue(MaliVenus.isMaliRenderer("Immortalis-G925"))
        assertTrue(MaliVenus.isMaliRenderer("mali-g610"))
    }

    @Test
    fun `other GPUs are never routed to venus`() {
        assertFalse(MaliVenus.isMaliRenderer("Adreno (TM) 740"))
        assertFalse(MaliVenus.isMaliRenderer("Qualcomm Adreno 830"))
        assertFalse(MaliVenus.isMaliRenderer("PowerVR D-Series DXT-48-1536"))
        assertFalse(MaliVenus.isMaliRenderer(""))
        assertFalse(MaliVenus.isMaliRenderer(null))
    }

    @Test
    fun `speech status names the active path on Mali only`() {
        assertNull(MaliVenus.statusText(mali = false, venusActive = false, available = true, toggleOn = true))
        assertEquals(
            "Mali Venus graphics active.",
            MaliVenus.statusText(mali = true, venusActive = true, available = true, toggleOn = true),
        )
        assertEquals(
            "Mali normal graphics active. Venus is off.",
            MaliVenus.statusText(mali = true, venusActive = false, available = true, toggleOn = false),
        )
        assertEquals(
            "Mali normal graphics active. Venus is not bundled.",
            MaliVenus.statusText(mali = true, venusActive = false, available = false, toggleOn = true),
        )
        assertEquals(
            "Mali normal graphics active.",
            MaliVenus.statusText(mali = true, venusActive = false, available = true, toggleOn = true),
        )
    }

    @Test
    fun `probe failure speaks which check failed and falls back to normal`() {
        assertEquals(
            "Mali normal graphics active. Venus probe failed: feature fillModeNonSolid is missing.",
            MaliVenus.statusText(
                mali = true,
                venusActive = false,
                available = true,
                toggleOn = true,
                probeFailure = "feature fillModeNonSolid is missing",
            ),
        )
    }

    @Test
    fun `mali venus switch keeps auto unset and explicit choices separate`() {
        // Stored form: "1" = explicit on, "0" = explicit off, absent/anything else = auto.
        assertNull(MaliVenus.decode(""))
        assertNull(MaliVenus.decode(null))
        assertNull(MaliVenus.decode("auto"))
        assertEquals(true, MaliVenus.decode("1"))
        assertEquals(false, MaliVenus.decode("0"))
        assertEquals("", MaliVenus.encode(null))
        assertEquals("1", MaliVenus.encode(true))
        assertEquals("0", MaliVenus.encode(false))

        // Auto requests on but is not explicit, so the MaliAutoRoute rule still keeps it off on G2-Ultra.
        assertEquals(true to false, MaliVenus.toggleFor(MaliVenus.decode("")))
        assertFalse(MaliAutoRoute.venusStandsIn(available = true, hostVulkanOk = true, venusOn = true, venusExplicit = false, gpuName = "Mali-G2-Ultra"))
        // Explicit on wins even on G2-Ultra; explicit off stays off on any Mali GPU.
        assertEquals(true to true, MaliVenus.toggleFor(MaliVenus.decode("1")))
        assertEquals(false to true, MaliVenus.toggleFor(MaliVenus.decode("0")))
        assertTrue(MaliAutoRoute.venusStandsIn(available = true, hostVulkanOk = true, venusOn = true, venusExplicit = true, gpuName = "Mali-G2-Ultra"))
        assertFalse(MaliAutoRoute.venusStandsIn(available = true, hostVulkanOk = true, venusOn = false, venusExplicit = true, gpuName = "Mali-G715"))
    }

    @Test
    fun `mali gamescope payload is staged on Mali gamescope sessions with or without venus`() {
        // Venus is not part of this choice: every Mali gamescope session uses the Mali payload.
        assertTrue(MaliVenus.maliGamescopePayload(mali = true, gamescopeSession = true))
        assertFalse(MaliVenus.maliGamescopePayload(mali = false, gamescopeSession = true))
        assertFalse(MaliVenus.maliGamescopePayload(mali = true, gamescopeSession = false))
        assertFalse(MaliVenus.maliGamescopePayload(mali = false, gamescopeSession = false))
    }

    @Test
    fun `mali gamescope session names the payload in speech on Mali gamescope sessions`() {
        assertEquals(
            "Mali Venus graphics active. Mali gamescope payload active.",
            MaliVenus.statusText(
                mali = true,
                venusActive = true,
                available = true,
                toggleOn = true,
                maliGamescope = true,
            ),
        )
        assertEquals(
            "Mali normal graphics active. Venus is off.",
            MaliVenus.statusText(
                mali = true,
                venusActive = false,
                available = true,
                toggleOn = false,
                maliGamescope = false,
            ),
        )
        assertEquals(
            "Mali normal graphics active. Venus is off. Mali gamescope payload active.",
            MaliVenus.statusText(
                mali = true,
                venusActive = false,
                available = true,
                toggleOn = false,
                maliGamescope = true,
            ),
        )
        assertNull(MaliVenus.statusText(mali = false, venusActive = false, available = true, toggleOn = true, maliGamescope = true))
    }

    @Test
    fun `venus env skips shm pixmaps on X11 and keeps shm for gamescope`() {
        val dir = File("/data/venus")
        val x11 = VenusComponent.guestEnv(dir, "/data/venus/vtest.sock", gamescope = false)
        assertTrue(x11.contains("MESA_VK_WSI_DEBUG=sw,noshm"))
        assertFalse(x11.contains("MESA_VK_WSI_DEBUG=sw"))
        assertTrue(x11.contains("VK_ICD_FILENAMES=/data/venus/virtio_icd.json"))
        assertTrue(x11.contains("DROIDDECK_MALI_COMPAT=1"))
        assertFalse(x11.contains("DISABLE_BCN_COMPUTE=1"))
        assertTrue(x11.contains("VN_DEBUG=vtest"))

        val gamescope = VenusComponent.guestEnv(dir, "/data/venus/vtest.sock", gamescope = true)
        assertTrue(gamescope.contains("MESA_VK_WSI_DEBUG=sw"))
        assertFalse(gamescope.contains("MESA_VK_WSI_DEBUG=sw,noshm"))
        assertTrue(gamescope.contains("VK_ICD_FILENAMES=/data/venus/virtio_icd.json"))
        assertTrue(gamescope.contains("VN_DEBUG=vtest"))
        assertTrue(gamescope.contains("VTEST_SOCKET_NAME=/data/venus/vtest.sock"))
        assertFalse(gamescope.contains("DISABLE_BCN_COMPUTE=1"))
    }

    @Test
    fun `mali gamescope venus session keeps the bcn layer off and uses wrapper bcn emulation`() {
        val envVars = com.winlator.core.envvars.EnvVars()
        envVars.put("ENABLE_BCN_COMPUTE", "1")
        envVars.put("BCN_COMPUTE_AUTO", "0")
        envVars.put("WRAPPER_EMULATE_BCN", "0")
        envVars.put("WRAPPER_USE_BCN_CACHE", "0")
        MaliVenus.applyGamescopeSessionEnv(envVars, "auto")
        assertFalse(envVars.has("ENABLE_BCN_COMPUTE"))
        assertFalse(envVars.has("BCN_COMPUTE_AUTO"))
        assertEquals("1", envVars.get("DISABLE_BCN_COMPUTE"))
        assertEquals("0", envVars.get("DROIDDECK_MALI_COMPAT"))
        assertEquals("0", envVars.get("DD_VENUS"))
        assertEquals("3", envVars.get("WRAPPER_EMULATE_BCN"))
        assertEquals("1", envVars.get("WRAPPER_USE_BCN_CACHE"))
        assertEquals("4x4", envVars.get("WRAPPER_ASTC_BLOCK"))

        // The other bcnEmulation choices keep GameNative's mapping: full = 2, none = 0,
        // partial = 1.
        val full = com.winlator.core.envvars.EnvVars()
        MaliVenus.applyGamescopeSessionEnv(full, "full")
        assertEquals("2", full.get("WRAPPER_EMULATE_BCN"))
        val none = com.winlator.core.envvars.EnvVars()
        MaliVenus.applyGamescopeSessionEnv(none, "none")
        assertEquals("0", none.get("WRAPPER_EMULATE_BCN"))
        val partial = com.winlator.core.envvars.EnvVars()
        MaliVenus.applyGamescopeSessionEnv(partial, "partial")
        assertEquals("1", partial.get("WRAPPER_EMULATE_BCN"))
    }

    @Test
    fun `mali gamescope log gates name the shim driver route`() {
        val envVars = com.winlator.core.envvars.EnvVars()
        MaliVenus.applyGamescopeLogEnv(envVars)
        assertEquals("1", envVars.get("GNDRM_LOG_VKSHIM"))
        assertEquals("1", envVars.get("GNDRM_LOG_SHIM"))
    }

    @Test
    fun `venus sessions use the dxvk sarek mali build for dxvk 1x and keep dxvk 2x or newer`() {
        // X11 and Gamescope Venus both bypass the wrapper SPIR-V pass (the Venus ICD drives the
        // Mali driver directly), so DXVK 1.x uses the Mali Sarek build for the 1.10.x shader bug.
        assertEquals("dxvk-1.11.1-sarek", MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-async-1.10.3"))
        assertEquals("dxvk-1.11.1-sarek", MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk"))
        assertEquals("dxvk-1.11.1-sarek", MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-1.10.3"))
        // DXVK 2.x and 3.x keep the configured build on Venus: the API 35 Venus ICD reports
        // Vulkan 1.3.354, so both as an id and as a config version they stay as configured.
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "DXVK-2.4.1-gplasync"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-2.7.1-1-gplasync-0"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk", dxvkVersion = "2.7.1-1-gplasync-0"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-3.2.1-1-gplasync-0"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk", dxvkVersion = "3.2.1-1-gplasync-0"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-3.1.1-0"))
        // Already on the Mali build: no change, so the session does not re-extract DXVK.
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "dxvk-1.11.1-sarek"))
        // Venus off and non-DXVK wrappers keep what is configured.
        assertNull(MaliVenus.venusDxvk(venusActive = false, dxwrapper = "dxvk-async-1.10.3"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "vkd3d-2.14.1"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "wined3d"))
        assertNull(MaliVenus.venusDxvk(venusActive = true, dxwrapper = "cnc-ddraw-6.6"))
    }

    @Test
    fun `gamescope guest env runs box64 through linker64 on modern android only`() {
        val guestEnv = listOf("VK_ICD_FILENAMES=/data/venus/virtio_icd.json", "VN_DEBUG=vtest")
        val command = "/data/usr/bin/box64 wine explorer.exe"
        // Modern Android: env -> linker64 -> app-data box64 (W^X refuses a direct execve).
        assertEquals(
            "/system/bin/env VK_ICD_FILENAMES=/data/venus/virtio_icd.json VN_DEBUG=vtest" +
                " /system/bin/linker64 /data/usr/bin/box64 wine explorer.exe",
            MaliVenus.gamescopeGuestCommand(command, guestEnv, modernAndroid = true),
        )
        // Legacy Android: direct exec, as before.
        assertEquals(
            "/system/bin/env VK_ICD_FILENAMES=/data/venus/virtio_icd.json VN_DEBUG=vtest" +
                " /data/usr/bin/box64 wine explorer.exe",
            MaliVenus.gamescopeGuestCommand(command, guestEnv, modernAndroid = false),
        )
        // No guest env: the command is untouched.
        assertEquals(command, MaliVenus.gamescopeGuestCommand(command, emptyList(), modernAndroid = true))
    }

    @Test
    fun `venus env writes the dxvk log to C on both routes`() {
        val dir = File("/data/venus")
        val x11 = VenusComponent.guestEnv(dir, "/data/venus/vtest.sock", gamescope = false)
        assertTrue(x11.contains("DXVK_LOG_LEVEL=info"))
        assertTrue(x11.contains("DXVK_LOG_PATH=C:/"))
        // Gamescope + Venus: the entries are in the guest env list, which the launcher puts on
        // the guest command only, never on the gamescope/Xwayland session env.
        val gamescope = VenusComponent.guestEnv(dir, "/data/venus/vtest.sock", gamescope = true)
        assertTrue(gamescope.contains("DXVK_LOG_LEVEL=info"))
        assertTrue(gamescope.contains("DXVK_LOG_PATH=C:/"))
    }

    @Test
    fun `gamescope payload variant is separate per GPU`() {
        assertEquals("20261226.1-voxdeck", app.gamenative.display.GamescopePayload.versionFor(mali = false))
        assertEquals("gamescope-gamenative-20261226.1-voxdeck.tzst", app.gamenative.display.GamescopePayload.archiveFor(mali = false))
        assertEquals("20261227.2-mali", app.gamenative.display.GamescopePayload.versionFor(mali = true))
        assertEquals("gamescope-gamenative-20261227.2-mali.tzst", app.gamenative.display.GamescopePayload.archiveFor(mali = true))
    }
}

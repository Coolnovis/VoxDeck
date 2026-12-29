package app.gamenative.accessibility.speech

import app.gamenative.accessibility.agm.AudiogameSetupRunner
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxDeckSpeechBridgeInjectorTest {

    @Test
    fun defaultKeepsNvda() {
        val original = "xxNVDAyy".toByteArray(Charsets.UTF_16LE)
        val result = VoxDeckSpeechBridgeInjector.applyTolkSpoof(original.copyOf(), "NVDA")
        assertArrayEquals(original, result)
    }

    @Test
    fun sapiReplacesNvda() {
        val result = VoxDeckSpeechBridgeInjector.applyTolkSpoof("xxNVDAyy".toByteArray(Charsets.UTF_16LE), "SAPI")
        assertArrayEquals("xxSAPIyy".toByteArray(Charsets.UTF_16LE), result)
    }

    private fun prefixWithWineAccess(): File {
        val prefix = Files.createTempDirectory("voxdeck-wine-access").toFile()
        val exe = File(prefix, "drive_c/voxdeck/wine-access/android-wine-access.exe")
        exe.parentFile?.mkdirs()
        exe.writeText("exe")
        return prefix
    }

    @Test
    fun `launch command starts the staged Wine Access exe explicitly`() {
        val prefix = prefixWithWineAccess()
        try {
            assertEquals(
                "wine C:\\voxdeck\\wine-access\\android-wine-access.exe",
                VoxDeckSpeechBridgeInjector.wineAccessLaunchCommand(prefix),
            )
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `launch command is null when Wine Access files are missing`() {
        val emptyPrefix = Files.createTempDirectory("voxdeck-wine-access-missing").toFile()
        try {
            assertNull(VoxDeckSpeechBridgeInjector.wineAccessLaunchCommand(emptyPrefix))
        } finally {
            emptyPrefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule does not spawn when Wine Access files are missing`() {
        val emptyPrefix = Files.createTempDirectory("voxdeck-wine-access-missing").toFile()
        try {
            var spawned = false
            val scheduled = VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = emptyPrefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                execShell = {},
                spawn = { _, _ -> spawned = true },
            )
            assertFalse(scheduled)
            assertFalse(spawned)
        } finally {
            emptyPrefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule returns before the game and starts Wine Access once after the server is up`() {
        val prefix = prefixWithWineAccess()
        try {
            var spawnName: String? = null
            var background: (() -> Unit)? = null
            val executed = mutableListOf<String>()
            val scheduled = VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                execShell = { command -> executed.add(command) },
                spawn = { name, body ->
                    spawnName = name
                    background = body
                },
                sleepMs = {},
                elapsedMs = { 0L },
                settleDelayMs = 0L,
            )

            assertTrue(scheduled)
            assertEquals("wine-access-launch", spawnName)
            assertTrue("launch must not block before the background work runs", executed.isEmpty())

            background!!.invoke()
            assertEquals(
                listOf("wine C:\\voxdeck\\wine-access\\android-wine-access.exe"),
                executed,
            )
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule waits for the guest Wine server and skips when the session ends`() {
        val prefix = prefixWithWineAccess()
        try {
            var now = 0L
            var polled = 0
            var executed = false
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = {
                    polled++
                    false
                },
                execShell = { executed = true },
                spawn = { _, body -> body() },
                sleepMs = { now += 100L },
                elapsedMs = { now },
                serverTimeoutMs = 1_000L,
            )
            assertTrue("expected more than one server poll", polled > 1)
            assertFalse(executed)

            var sessionChecks = 0
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = {
                    sessionChecks++
                    false
                },
                isWineServerRunning = { false },
                execShell = { executed = true },
                spawn = { _, body -> body() },
                sleepMs = {},
                elapsedMs = { 0L },
                serverTimeoutMs = 10_000L,
            )
            assertTrue("expected a session check", sessionChecks > 0)
            assertFalse(executed)
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `saved off stops Wine Access completely in X11 and Gamescope`() {
        val prefix = prefixWithWineAccess()
        try {
            val enabled = WineAccessGate.isEnabled("false")
            for (display in listOf("X11", "GAMESCOPE")) {
                var listenerRegistered = false
                var executed = false
                val armed = VoxDeckSpeechBridgeInjector.armSessionWineAccess(
                    enabled = enabled,
                    displayServer = display,
                    winePrefix = prefix,
                    addOnGuestStarted = { listenerRegistered = true },
                    sessionActive = { true },
                    isWineServerRunning = { true },
                    execShell = { executed = true },
                    spawn = { _, body -> body() },
                    sleepMs = {},
                    elapsedMs = { 0L },
                    settleDelayMs = 0L,
                )
                assertFalse("$display must not arm Wine Access when the switch is off", armed)
                assertFalse("$display must not register a launch listener", listenerRegistered)
                assertFalse("$display must not start Wine Access", executed)
            }
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `saved on starts Wine Access for an installer fallback`() {
        val prefix = prefixWithWineAccess()
        try {
            val silent = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-"
            assertTrue(AudiogameSetupRunner.shouldFallbackToInteractiveInstall(silent, "", markerExists = true))
            var listener: Runnable? = null
            for (display in listOf("X11", "GAMESCOPE")) {
                val executed = mutableListOf<String>()
                listener = null
                val armed = VoxDeckSpeechBridgeInjector.armSessionWineAccess(
                    enabled = WineAccessGate.isEnabled("true"),
                    displayServer = display,
                    winePrefix = prefix,
                    addOnGuestStarted = { listener = it },
                    sessionActive = { true },
                    isWineServerRunning = { true },
                    execShell = { command -> executed.add(command) },
                    spawn = { _, body -> body() },
                    sleepMs = {},
                    elapsedMs = { 0L },
                    settleDelayMs = 0L,
                )
                assertTrue("$display must arm Wine Access when the switch is on", armed)
                listener!!.run()
                assertEquals(
                    listOf("wine C:\\voxdeck\\wine-access\\android-wine-access.exe"),
                    executed,
                )
            }
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule skips when the Wine server never comes up before timeout`() {
        val prefix = prefixWithWineAccess()
        try {
            var now = 0L
            var executed = false
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { false },
                execShell = { executed = true },
                spawn = { _, body -> body() },
                sleepMs = { now += 250_000L },
                elapsedMs = { now },
                serverTimeoutMs = 1_000L,
            )
            assertFalse(executed)
        } finally {
            prefix.deleteRecursively()
        }
    }
}

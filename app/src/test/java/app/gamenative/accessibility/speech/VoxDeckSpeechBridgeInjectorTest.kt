package app.gamenative.accessibility.speech

import app.gamenative.accessibility.agm.AudiogameSetupRunner
import com.winlator.core.envvars.EnvVars
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxDeckSpeechBridgeInjectorTest {

    private val readyBridge = VoxDeckSpeechBridgeInjector.WineAccessBridge(4567, "live-token")
    private val readyDiagnostics = VoxDeckSpeechBridgeServer.BridgeDiagnostics(
        listening = true,
        port = 4567,
        receivedMessages = 2,
        wineAccessMessages = 1,
    )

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

    private fun EnvVars.speech(): EnvVars = apply {
        put("VOXDECK_SPEECH_PORT", "3458")
        put("VOXDECK_SPEECH_TOKEN", "game-token")
        put("WINEDLLOVERRIDES", "foo=n,b;sapi=n,b")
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
    fun `speech environment keeps the game speech variables and SAPI override`() {
        val gameEnv = EnvVars().speech().apply {
            put("PATH", "/wine/bin")
            put("WINEPREFIX", "/prefix")
        }
        assertEquals(
            mapOf(
                "VOXDECK_SPEECH_PORT" to "3458",
                "VOXDECK_SPEECH_TOKEN" to "game-token",
                "WINEDLLOVERRIDES" to "foo=n,b;sapi=n,b",
            ),
            VoxDeckSpeechBridgeInjector.speechEnvironment(gameEnv),
        )
    }

    @Test
    fun `launch environment uses the live bridge port and token`() {
        val launchEnv = VoxDeckSpeechBridgeInjector.buildWineAccessLaunchEnv(
            speechEnv = mapOf(
                "VOXDECK_SPEECH_PORT" to "3458",
                "VOXDECK_SPEECH_TOKEN" to "stale-token",
                "WINEDLLOVERRIDES" to "sapi=n,b",
            ),
            bridge = readyBridge,
        )
        assertEquals("4567", launchEnv["VOXDECK_SPEECH_PORT"])
        assertEquals("live-token", launchEnv["VOXDECK_SPEECH_TOKEN"])
        assertEquals("sapi=n,b", launchEnv["WINEDLLOVERRIDES"])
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
                execShell = { _, _ ->
                    spawned = true
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
            )
            assertFalse(scheduled)
            assertFalse(spawned)
        } finally {
            emptyPrefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule returns before the game and passes the speech environment to Wine Access`() {
        val prefix = prefixWithWineAccess()
        try {
            var spawnName: String? = null
            var background: (() -> Unit)? = null
            val executed = mutableListOf<Pair<String, Map<String, String>>>()
            var readyChecks = 0
            val scheduled = VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                speechEnv = EnvVars().speech().let(VoxDeckSpeechBridgeInjector::speechEnvironment),
                execShell = { command, env ->
                    executed.add(command to env)
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = {
                    readyChecks++
                    it == readyBridge.port
                },
                bridgeDiagnostics = { readyDiagnostics },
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
            assertEquals(1, readyChecks)
            assertEquals(1, executed.size)
            assertEquals(
                "wine C:\\voxdeck\\wine-access\\android-wine-access.exe",
                executed.single().first,
            )
            val env = executed.single().second
            assertEquals("4567", env["VOXDECK_SPEECH_PORT"])
            assertEquals("live-token", env["VOXDECK_SPEECH_TOKEN"])
            assertEquals("foo=n,b;sapi=n,b", env["WINEDLLOVERRIDES"])

            val diagnostic = VoxDeckSpeechBridgeInjector.wineAccessDiagnosticFile(prefix).readText()
            assertTrue(diagnostic.contains("exit_code=0"))
            assertTrue(diagnostic.contains("bridge_ready=true"))
            assertTrue(diagnostic.contains("bridge_wine_access_messages=1"))
            assertFalse("diagnostic must not write the speech token", diagnostic.contains("live-token"))
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule waits until the bridge server is ready before starting Wine Access`() {
        val prefix = prefixWithWineAccess()
        try {
            var now = 0L
            var ready = false
            var launchedAt = -1L
            val started = mutableListOf<String>()
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                speechEnv = mapOf("VOXDECK_SPEECH_PORT" to "3458"),
                execShell = { command, _ ->
                    launchedAt = now
                    started.add(command)
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { ready },
                bridgeDiagnostics = { readyDiagnostics },
                spawn = { _, body -> body() },
                sleepMs = { delay ->
                    now += delay
                    if (now >= 300L) ready = true
                },
                elapsedMs = { now },
                settleDelayMs = 100L,
                bridgeTimeoutMs = 2_000L,
            )
            assertTrue("expected bridge readiness to be awaited", launchedAt >= 300L)
            assertEquals(listOf("wine C:\\voxdeck\\wine-access\\android-wine-access.exe"), started)
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `schedule does not launch when the bridge never becomes ready`() {
        val prefix = prefixWithWineAccess()
        try {
            var now = 0L
            var started = false
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                execShell = { _, _ ->
                    started = true
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { false },
                bridgeDiagnostics = { readyDiagnostics },
                spawn = { _, body -> body() },
                sleepMs = { now += it },
                elapsedMs = { now },
                settleDelayMs = 0L,
                bridgeTimeoutMs = 500L,
            )
            assertFalse("Wine Access must not start without a listening bridge", started)
            val diagnostic = VoxDeckSpeechBridgeInjector.wineAccessDiagnosticFile(prefix).readText()
            assertTrue(diagnostic.contains("status=failed"))
            assertTrue(diagnostic.contains("speech bridge not listening on 127.0.0.1:4567"))
        } finally {
            prefix.deleteRecursively()
        }
    }

    @Test
    fun `diagnostic records a non-zero exit code and error output`() {
        val prefix = prefixWithWineAccess()
        try {
            VoxDeckSpeechBridgeInjector.scheduleWineAccessLaunch(
                winePrefix = prefix,
                sessionActive = { true },
                isWineServerRunning = { true },
                execShell = { _, _ ->
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(193, "menu DLL load failed")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { true },
                bridgeDiagnostics = { readyDiagnostics },
                spawn = { _, body -> body() },
                sleepMs = {},
                elapsedMs = { 0L },
                settleDelayMs = 0L,
            )
            val diagnostic = VoxDeckSpeechBridgeInjector.wineAccessDiagnosticFile(prefix).readText()
            assertTrue(diagnostic.contains("status=failed"))
            assertTrue(diagnostic.contains("exit_code=193"))
            assertTrue(diagnostic.contains("output=menu DLL load failed"))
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
                execShell = { _, _ ->
                    executed = true
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { true },
                bridgeDiagnostics = { readyDiagnostics },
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
                execShell = { _, _ ->
                    executed = true
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { true },
                bridgeDiagnostics = { readyDiagnostics },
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
                    speechEnv = emptyMap(),
                    addOnGuestStarted = { listenerRegistered = true },
                    sessionActive = { true },
                    isWineServerRunning = { true },
                    execShell = { _, _ ->
                        executed = true
                        VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                    },
                    resolveBridge = { readyBridge },
                    isBridgeReady = { true },
                    bridgeDiagnostics = { readyDiagnostics },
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
                val executed = mutableListOf<Pair<String, Map<String, String>>>()
                listener = null
                val armed = VoxDeckSpeechBridgeInjector.armSessionWineAccess(
                    enabled = WineAccessGate.isEnabled("true"),
                    displayServer = display,
                    winePrefix = prefix,
                    speechEnv = EnvVars().speech().let(VoxDeckSpeechBridgeInjector::speechEnvironment),
                    addOnGuestStarted = { listener = it },
                    sessionActive = { true },
                    isWineServerRunning = { true },
                    execShell = { command, env ->
                        executed.add(command to env)
                        VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                    },
                    resolveBridge = { readyBridge },
                    isBridgeReady = { true },
                    bridgeDiagnostics = { readyDiagnostics },
                    spawn = { _, body -> body() },
                    sleepMs = {},
                    elapsedMs = { 0L },
                    settleDelayMs = 0L,
                )
                assertTrue("$display must arm Wine Access when the switch is on", armed)
                listener!!.run()
                assertEquals(1, executed.size)
                assertEquals(
                    "wine C:\\voxdeck\\wine-access\\android-wine-access.exe",
                    executed.single().first,
                )
                assertEquals("4567", executed.single().second["VOXDECK_SPEECH_PORT"])
                assertEquals("live-token", executed.single().second["VOXDECK_SPEECH_TOKEN"])
                assertEquals("foo=n,b;sapi=n,b", executed.single().second["WINEDLLOVERRIDES"])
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
                execShell = { _, _ ->
                    executed = true
                    VoxDeckSpeechBridgeInjector.WineAccessExecResult(0, "")
                },
                resolveBridge = { readyBridge },
                isBridgeReady = { true },
                bridgeDiagnostics = { readyDiagnostics },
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

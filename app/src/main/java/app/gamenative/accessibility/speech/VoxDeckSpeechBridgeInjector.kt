package app.gamenative.accessibility.speech

import android.content.Context
import com.winlator.core.WineRegistryEditor
import com.winlator.core.envvars.EnvVars
import com.winlator.xenvironment.ImageFs
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import timber.log.Timber

/**
 * Stages VoxDeck's pure Windows PE accessibility binaries into the Wine prefix:
 *  1. nvdaControllerClient32/64.dll and Tolk.dll (instant NVDA/Tolk speech bridge)
 *  2. android-wine-access.exe + 32/64-bit hook DLLs (UIA notifications for Prism mods,
 *     Win32 menus, standard Edit/Scintilla typing, and Win32 control/dialog focus reading)
 *
 * Also registers android-wine-access.exe under HKLM\Software\Microsoft\Windows\CurrentVersion\Run
 * for compatibility, but VoxDeck starts it explicitly at container session start: Wine only
 * processes Run keys during wineboot, and VoxDeck starts games with `wine explorer` directly.
 */
object VoxDeckSpeechBridgeInjector {

    private const val SPEECH_ASSET_ROOT = "voxdeck/speech-bridge"
    private const val WINE_ACCESS_ASSET_ROOT = "voxdeck/wine-access"
    private const val WINE_ACCESS_REL_DIR = "drive_c/voxdeck/wine-access"
    private const val WINE_ACCESS_WIN_PATH = "C:\\voxdeck\\wine-access\\android-wine-access.exe"
    private const val WINE_ACCESS_DIAGNOSTIC_REL_PATH = "drive_c/voxdeck/wine-access/startup.log"
    private const val RUN_REG_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"

    internal data class WineAccessExecResult(val exitCode: Int, val output: String)
    internal data class WineAccessBridge(val port: Int, val token: String)

    private val WINE_ACCESS_FILES = listOf(
        "android-wine-access.exe",
        "wine-access-menu.dll",
        "wine-access-menu32.dll",
        "wine-access-menu-host32.exe",
    )

    fun prepareForWineLaunch(
        context: Context,
        imageFs: ImageFs,
        envVars: EnvVars,
        isWin64: Boolean,
        screenReaderSpoof: String = "NVDA",
    ) {
        VoxDeckSpeechRouter.init(context)
        val port = VoxDeckSpeechBridgeServer.start()
        val token = VoxDeckSpeechBridgeServer.sessionToken

        envVars.put("VOXDECK_SPEECH_PORT", port.toString())
        if (token.isNotEmpty()) {
            envVars.put("VOXDECK_SPEECH_TOKEN", token)
        }

        val winePrefix = File(imageFs.wineprefix)
        val system32 = File(winePrefix, "drive_c/windows/system32")
        val syswow64 = File(winePrefix, "drive_c/windows/syswow64")

        if (isWin64) {
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x64/nvdaControllerClient64.dll", File(system32, "nvdaControllerClient64.dll"))
            copyTolkAsset(context, "$SPEECH_ASSET_ROOT/x64/Tolk.dll", File(system32, "Tolk.dll"), screenReaderSpoof)
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x64/sapi.dll", File(system32, "sapi.dll"))
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x86/nvdaControllerClient32.dll", File(syswow64, "nvdaControllerClient32.dll"))
            copyTolkAsset(context, "$SPEECH_ASSET_ROOT/x86/Tolk.dll", File(syswow64, "Tolk.dll"), screenReaderSpoof)
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x86/sapi.dll", File(syswow64, "sapi.dll"))
        } else {
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x86/nvdaControllerClient32.dll", File(system32, "nvdaControllerClient32.dll"))
            copyTolkAsset(context, "$SPEECH_ASSET_ROOT/x86/Tolk.dll", File(system32, "Tolk.dll"), screenReaderSpoof)
            copyAssetToFile(context, "$SPEECH_ASSET_ROOT/x86/sapi.dll", File(system32, "sapi.dll"))
        }

        // Prefer VoxDeck's native SAPI 5 COM bridge DLL over Wine's speech-dispatcher stub.
        val existingOverrides = envVars.get("WINEDLLOVERRIDES")
        if (!existingOverrides.contains("sapi=")) {
            val next = if (existingOverrides.isBlank()) "sapi=n,b" else "$existingOverrides;sapi=n,b"
            envVars.put("WINEDLLOVERRIDES", next)
        }

        val wineAccessDir = File(winePrefix, WINE_ACCESS_REL_DIR)
        for (fileName in WINE_ACCESS_FILES) {
            copyAssetToFile(context, "$WINE_ACCESS_ASSET_ROOT/$fileName", File(wineAccessDir, fileName))
        }

        registerAutoStartAndSapi(winePrefix, isWin64)

        Timber.i(
            "[VoxDeckBridge] Staged speech DLLs + android-wine-access into %s (win64=%b, port=%d)",
            winePrefix.absolutePath,
            isWin64,
            port,
        )
    }

    /**
     * Explicit command to start Wine Access in a container session. Returns null when the staged
     * executable is missing, so a broken or old prefix never fails the game launch.
     */
    internal fun wineAccessLaunchCommand(winePrefix: File): String? {
        val exe = File(winePrefix, "$WINE_ACCESS_REL_DIR/android-wine-access.exe")
        if (!exe.isFile) return null
        return "wine $WINE_ACCESS_WIN_PATH"
    }

    /** The exact speech variables that prepareForWineLaunch() put on the game environment. */
    internal fun speechEnvironment(envVars: EnvVars?): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (envVars == null) return result
        val port = envVars.get("VOXDECK_SPEECH_PORT").trim()
        if (port.isNotEmpty()) result["VOXDECK_SPEECH_PORT"] = port
        val token = envVars.get("VOXDECK_SPEECH_TOKEN").trim()
        if (token.isNotEmpty()) result["VOXDECK_SPEECH_TOKEN"] = token
        val overrides = envVars.get("WINEDLLOVERRIDES")
        if (overrides.isNotEmpty()) result["WINEDLLOVERRIDES"] = overrides
        return result
    }

    /** Uses the live bridge port and token, never a stale copy from the game environment. */
    internal fun buildWineAccessLaunchEnv(
        speechEnv: Map<String, String>,
        bridge: WineAccessBridge,
    ): Map<String, String> {
        val result = LinkedHashMap(speechEnv)
        result["VOXDECK_SPEECH_PORT"] = bridge.port.toString()
        if (bridge.token.isNotEmpty()) {
            result["VOXDECK_SPEECH_TOKEN"] = bridge.token
        } else {
            result.remove("VOXDECK_SPEECH_TOKEN")
        }
        return result
    }

    internal fun wineAccessDiagnosticFile(winePrefix: File): File =
        File(winePrefix, WINE_ACCESS_DIAGNOSTIC_REL_PATH)

    private fun diagnosticText(lines: List<String>): String =
        buildString { for (line in lines) append(line).append('\n') }

    private fun envSummary(env: Map<String, String>): String {
        val parts = mutableListOf<String>()
        val port = env["VOXDECK_SPEECH_PORT"]
        parts.add("VOXDECK_SPEECH_PORT=" + (port ?: "missing"))
        parts.add("VOXDECK_SPEECH_TOKEN=" + if (env["VOXDECK_SPEECH_TOKEN"].isNullOrEmpty()) "missing" else "present")
        val overrides = env["WINEDLLOVERRIDES"]
        if (!overrides.isNullOrEmpty()) parts.add("WINEDLLOVERRIDES=$overrides")
        return parts.joinToString(",")
    }

    private fun writeWineAccessDiagnostic(winePrefix: File, lines: List<String>) {
        runCatching {
            val file = wineAccessDiagnosticFile(winePrefix)
            file.parentFile?.mkdirs()
            file.writeText(diagnosticText(lines))
        }.onFailure { Timber.w(it, "[VoxDeckBridge] Could not write Wine Access diagnostic") }
    }

    /**
     * Arms the explicit Wine Access start for one session when the per-container switch is on.
     * Runs for X11 and Gamescope. Returns false without registering a listener when the switch is
     * off or the staged exe is missing. A listener starts Wine Access after each guest launch,
     * cancelling older waits when the next pre-install step or guest starts.
     */
    internal fun armSessionWineAccess(
        enabled: Boolean,
        displayServer: String,
        winePrefix: File,
        speechEnv: Map<String, String> = emptyMap(),
        addOnGuestStarted: (Runnable) -> Unit,
        sessionActive: () -> Boolean,
        isWineServerRunning: () -> Boolean,
        execShell: (String, Map<String, String>) -> WineAccessExecResult,
        resolveBridge: () -> WineAccessBridge = {
            val port = VoxDeckSpeechBridgeServer.start()
            WineAccessBridge(port, VoxDeckSpeechBridgeServer.sessionToken)
        },
        isBridgeReady: (Int) -> Boolean = { VoxDeckSpeechBridgeServer.isReadyOn(it) },
        bridgeDiagnostics: () -> VoxDeckSpeechBridgeServer.BridgeDiagnostics = {
            VoxDeckSpeechBridgeServer.diagnostics()
        },
        spawn: (String, () -> Unit) -> Unit = { name, body ->
            Thread(body, name).apply { isDaemon = true }.start()
        },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
        serverTimeoutMs: Long = 120_000L,
        settleDelayMs: Long = 300L,
        bridgeTimeoutMs: Long = 10_000L,
    ): Boolean {
        if (!enabled) {
            Timber.i("[VoxDeckBridge] Use Wine Access is off; skipping Wine Access launch (%s)", displayServer)
            return false
        }
        if (wineAccessLaunchCommand(winePrefix) == null) {
            Timber.i("[VoxDeckBridge] android-wine-access.exe is not staged in %s; skipping Wine Access launch", winePrefix.absolutePath)
            return false
        }
        val launches = AtomicInteger()
        addOnGuestStarted(Runnable {
            val launch = launches.incrementAndGet()
            scheduleWineAccessLaunch(
                winePrefix = winePrefix,
                sessionActive = { sessionActive() && launch == launches.get() },
                isWineServerRunning = isWineServerRunning,
                speechEnv = speechEnv,
                execShell = execShell,
                resolveBridge = resolveBridge,
                isBridgeReady = isBridgeReady,
                bridgeDiagnostics = bridgeDiagnostics,
                spawn = spawn,
                sleepMs = sleepMs,
                elapsedMs = elapsedMs,
                serverTimeoutMs = serverTimeoutMs,
                settleDelayMs = settleDelayMs,
                bridgeTimeoutMs = bridgeTimeoutMs,
            )
        })
        return true
    }

    /**
     * Schedules the explicit Wine Access start on a background thread once the guest's Wine
     * server and the speech bridge are ready. [execShell] receives the command and the explicit
     * launch environment, and returns the process exit code and output. [spawn] defaults to
     * starting a daemon thread, so the game launch never waits for the bridge.
     */
    internal fun scheduleWineAccessLaunch(
        winePrefix: File,
        sessionActive: () -> Boolean,
        isWineServerRunning: () -> Boolean,
        execShell: (String, Map<String, String>) -> WineAccessExecResult,
        speechEnv: Map<String, String> = emptyMap(),
        resolveBridge: () -> WineAccessBridge = {
            val port = VoxDeckSpeechBridgeServer.start()
            WineAccessBridge(port, VoxDeckSpeechBridgeServer.sessionToken)
        },
        isBridgeReady: (Int) -> Boolean = { VoxDeckSpeechBridgeServer.isReadyOn(it) },
        bridgeDiagnostics: () -> VoxDeckSpeechBridgeServer.BridgeDiagnostics = {
            VoxDeckSpeechBridgeServer.diagnostics()
        },
        spawn: (String, () -> Unit) -> Unit = { name, body ->
            Thread(body, name).apply { isDaemon = true }.start()
        },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
        serverTimeoutMs: Long = 120_000L,
        settleDelayMs: Long = 300L,
        bridgeTimeoutMs: Long = 10_000L,
    ): Boolean {
        val command = wineAccessLaunchCommand(winePrefix) ?: return false
        spawn("wine-access-launch") {
            runCatching {
                writeWineAccessDiagnostic(winePrefix, listOf(
                    "status=waiting_for_wineserver",
                    "command=$command",
                ))
                val deadline = elapsedMs() + serverTimeoutMs
                while (!isWineServerRunning()) {
                    if (!sessionActive()) return@runCatching
                    if (elapsedMs() > deadline) {
                        val message = "the guest's wineserver did not come up"
                        writeWineAccessDiagnostic(winePrefix, listOf(
                            "status=failed",
                            "command=$command",
                            "error=$message",
                        ))
                        Timber.w("[VoxDeckBridge] Wine Access not started: %s", message)
                        return@runCatching
                    }
                    sleepMs(250L)
                }
                if (settleDelayMs > 0) sleepMs(settleDelayMs)
                if (!sessionActive() || !isWineServerRunning()) return@runCatching

                val bridge = resolveBridge()
                val launchEnv = buildWineAccessLaunchEnv(speechEnv, bridge)
                writeWineAccessDiagnostic(winePrefix, listOf(
                    "status=waiting_for_bridge",
                    "command=$command",
                    "port=${bridge.port}",
                    "environment=${envSummary(launchEnv)}",
                ))
                val bridgeDeadline = elapsedMs() + bridgeTimeoutMs
                while (!isBridgeReady(bridge.port)) {
                    if (!sessionActive()) return@runCatching
                    if (elapsedMs() > bridgeDeadline) {
                        val message = "speech bridge not listening on 127.0.0.1:${bridge.port}"
                        writeWineAccessDiagnostic(winePrefix, listOf(
                            "status=failed",
                            "command=$command",
                            "port=${bridge.port}",
                            "environment=${envSummary(launchEnv)}",
                            "error=$message",
                        ))
                        Timber.w("[VoxDeckBridge] Wine Access not started: %s", message)
                        return@runCatching
                    }
                    sleepMs(100L)
                }
                if (!sessionActive() || !isWineServerRunning()) return@runCatching

                writeWineAccessDiagnostic(winePrefix, listOf(
                    "status=starting",
                    "command=$command",
                    "port=${bridge.port}",
                    "bridge_ready=true",
                    "environment=${envSummary(launchEnv)}",
                ))
                Timber.i("[VoxDeckBridge] Starting Wine Access: %s (port=%d, env=%s)", command, bridge.port, envSummary(launchEnv))
                val result = execShell(command, launchEnv)
                val bridgeState = bridgeDiagnostics()
                writeWineAccessDiagnostic(winePrefix, listOf(
                    "status=" + if (result.exitCode == 0) "exited" else "failed",
                    "command=$command",
                    "port=${bridge.port}",
                    "bridge_ready=true",
                    "environment=${envSummary(launchEnv)}",
                    "exit_code=${result.exitCode}",
                    "output=${result.output.replace('\r', ' ').replace('\n', ' ').take(2000).ifEmpty { "(none)" }}",
                    "bridge_listening=${bridgeState.listening}",
                    "bridge_received_messages=${bridgeState.receivedMessages}",
                    "bridge_wine_access_messages=${bridgeState.wineAccessMessages}",
                ))
                Timber.i("[VoxDeckBridge] Wine Access exited with code %d (bridge messages=%d)", result.exitCode, bridgeState.wineAccessMessages)
            }.onFailure { error ->
                writeWineAccessDiagnostic(winePrefix, listOf(
                    "status=failed",
                    "command=$command",
                    "error=${error.javaClass.simpleName}: ${error.message}",
                ))
                Timber.w(error, "[VoxDeckBridge] Wine Access launch failed")
            }
        }
        return true
    }

    private fun registerAutoStartAndSapi(winePrefix: File, isWin64: Boolean) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.isFile) {
            Timber.d("[VoxDeckBridge] system.reg not yet created at %s; skipping registry registration", systemReg.absolutePath)
            return
        }
        try {
            WineRegistryEditor(systemReg).use { editor ->
                editor.setCreateKeyIfNotExist(true)
                editor.setStringValue(RUN_REG_KEY, "VoxDeckWineAccess", WINE_ACCESS_WIN_PATH)

                // Register CLSID_SpVoice and ProgID SAPI.SpVoice for SAPI 5 COM and VB6 CreateObject games.
                val spVoiceClsid = "{96749377-3391-11D2-9EE3-00C04F797396}"
                editor.setStringValue("Software\\Classes\\SAPI.SpVoice", "", "VoxDeck SpVoice")
                editor.setStringValue("Software\\Classes\\SAPI.SpVoice\\CLSID", "", spVoiceClsid)
                editor.setStringValue("Software\\Classes\\CLSID\\$spVoiceClsid", "", "VoxDeck SpVoice")
                editor.setStringValue("Software\\Classes\\CLSID\\$spVoiceClsid\\InprocServer32", "", "C:\\windows\\system32\\sapi.dll")
                editor.setStringValue("Software\\Classes\\CLSID\\$spVoiceClsid\\InprocServer32", "ThreadingModel", "Both")
                if (isWin64) {
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid", "", "VoxDeck SpVoice")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid\\InprocServer32", "", "C:\\windows\\syswow64\\sapi.dll")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid\\InprocServer32", "ThreadingModel", "Both")
                }

                // Register CLSID_SpMemoryStream and ProgID SAPI.SpMemoryStream. Games that render
                // speech into memory to play it themselves (Manamon 2, for one) create this before
                // every Speak; without it they give up and say nothing. The bridge's stream stays
                // empty because the text has already gone to the screen reader.
                val spMemoryStreamClsid = "{5FB7EF7D-DFF4-468A-B6B7-2FCBD188F994}"
                editor.setStringValue("Software\\Classes\\SAPI.SpMemoryStream", "", "VoxDeck SpMemoryStream")
                editor.setStringValue("Software\\Classes\\SAPI.SpMemoryStream\\CLSID", "", spMemoryStreamClsid)
                editor.setStringValue("Software\\Classes\\CLSID\\$spMemoryStreamClsid", "", "VoxDeck SpMemoryStream")
                editor.setStringValue("Software\\Classes\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "", "C:\\windows\\system32\\sapi.dll")
                editor.setStringValue("Software\\Classes\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "ThreadingModel", "Both")
                if (isWin64) {
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid", "", "VoxDeck SpMemoryStream")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "", "C:\\windows\\syswow64\\sapi.dll")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "ThreadingModel", "Both")
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckBridge] Failed to register VoxDeckWineAccess/SAPI in system.reg")
        }
    }

    private fun copyTolkAsset(context: Context, assetPath: String, destination: File, screenReaderSpoof: String) {
        try {
            destination.parentFile?.mkdirs()
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            destination.writeBytes(applyTolkSpoof(bytes, screenReaderSpoof))
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckBridge] Failed to stage %s -> %s", assetPath, destination.absolutePath)
        }
    }

    internal fun applyTolkSpoof(bytes: ByteArray, screenReaderSpoof: String): ByteArray {
        if (!screenReaderSpoof.equals("SAPI", ignoreCase = true)) return bytes
        val from = "NVDA".toByteArray(Charsets.UTF_16LE)
        val to = "SAPI".toByteArray(Charsets.UTF_16LE)
        val offset = bytes.indices.firstOrNull { i ->
            i + from.size <= bytes.size && from.indices.all { j -> bytes[i + j] == from[j] }
        }
        if (offset != null) for (j in to.indices) bytes[offset + j] = to[j]
        return bytes
    }

    private fun copyAssetToFile(context: Context, assetPath: String, destination: File) {
        try {
            destination.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                destination.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckBridge] Failed to stage %s -> %s", assetPath, destination.absolutePath)
        }
    }
}

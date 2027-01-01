package app.gamenative.accessibility.speech

import android.content.Context
import app.gamenative.accessibility.agm.AudiogameInstaller
import app.gamenative.accessibility.mods.AccessibilityModInstaller
import app.gamenative.accessibility.mods.AccessibilityModRecipe
import app.gamenative.accessibility.mods.AccessibilityModRecipes
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.PreInstallSteps
import com.winlator.container.Container
import com.winlator.core.WineRegistryEditor
import com.winlator.core.envvars.EnvVars
import com.winlator.xenvironment.ImageFs
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private const val WINE_ACCESS_OUTPUT_REL_PATH = "drive_c/voxdeck/wine-access/startup-output.log"
    private const val SPEECH_BRIDGE_LOG_REL_PATH = "drive_c/voxdeck/wine-access/speech-bridge.log"
    internal const val GAMESCOPE_DISPLAY_SERVER = "GAMESCOPE"
    internal const val X11_DISPLAY = ":0"
    internal const val WINE_ACCESS_DESKTOP_ENV = "VOXDECK_WINE_DESKTOP"
    internal const val WINE_ACCESS_PROGRESS_ENV = "VOXDECK_SPEECH_PROGRESS"
    internal const val SESSION_DESKTOP = "shell"
    private const val RUN_REG_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val SAPI_DLL_OVERRIDE = "sapi=n,b"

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
        appId: String = "",
        container: Container? = null,
    ) {
        val prepareStarted = System.nanoTime() / 1_000_000L
        val winePrefix = File(imageFs.wineprefix)
        Timber.i(
            "[VoxDeckBridge] prepareForWineLaunch start prefix=%s win64=%b",
            winePrefix.absolutePath,
            isWin64,
        )
        VoxDeckSpeechRouter.init(context)
        val port = VoxDeckSpeechBridgeServer.start()
        val token = VoxDeckSpeechBridgeServer.sessionToken

        envVars.put("VOXDECK_SPEECH_PORT", port.toString())
        if (token.isNotEmpty()) {
            envVars.put("VOXDECK_SPEECH_TOKEN", token)
        }

        val system32 = File(winePrefix, "drive_c/windows/system32")
        val syswow64 = File(winePrefix, "drive_c/windows/syswow64")

        val speechStageStarted = System.nanoTime() / 1_000_000L
        Timber.i("[VoxDeckBridge] prepareForWineLaunch stage speech DLLs start")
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
        Timber.i(
            "[VoxDeckBridge] prepareForWineLaunch stage speech DLLs end elapsed=%dms",
            System.nanoTime() / 1_000_000L - speechStageStarted,
        )

        // Only games whose installed accessibility recipe opts in use VoxDeck's native SAPI bridge.
        applySapiOverrideForGame(context, envVars, appId, container)

        val wineAccessStarted = System.nanoTime() / 1_000_000L
        Timber.i("[VoxDeckBridge] prepareForWineLaunch stage wine-access start")
        val wineAccessDir = File(winePrefix, WINE_ACCESS_REL_DIR)
        for (fileName in WINE_ACCESS_FILES) {
            copyAssetToFile(context, "$WINE_ACCESS_ASSET_ROOT/$fileName", File(wineAccessDir, fileName))
        }
        // Each session starts a fresh speech-bridge.log (written by the NVDA/Tolk bridges).
        File(winePrefix, SPEECH_BRIDGE_LOG_REL_PATH).delete()
        Timber.i(
            "[VoxDeckBridge] prepareForWineLaunch stage wine-access end elapsed=%dms",
            System.nanoTime() / 1_000_000L - wineAccessStarted,
        )

        val registryStarted = System.nanoTime() / 1_000_000L
        Timber.i("[VoxDeckBridge] prepareForWineLaunch register registry start")
        registerAutoStartAndSapi(winePrefix, isWin64)
        Timber.i(
            "[VoxDeckBridge] prepareForWineLaunch register registry end elapsed=%dms",
            System.nanoTime() / 1_000_000L - registryStarted,
        )

        // No prefix scan here. Scanning drive_c on the launch thread would delay the setup
        // launch. Bundled DLLs are patched only by the bounded background watcher below.
        Timber.i(
            "[VoxDeckBridge] prepareForWineLaunch end elapsed=%dms (port=%d, no prefix scan)",
            System.nanoTime() / 1_000_000L - prepareStarted,
            port,
        )
    }

    /**
     * Keeps bundled accessible_output2 NVDA/Tolk copies in the prefix pointed at VoxDeck's bridge
     * while a session is open. An interactive installer can extract a game and start it from its
     * finish page before the next launch's AudiogameSetupRunner patch; this closes that gap.
     *
     * The watcher never runs on the launch thread. Each scan runs on its own low-priority daemon
     * worker with a hard timeout; the watcher stops if the worker does not finish in time.
     */
    fun watchBundledSpeechDlls(
        context: Context?,
        winePrefix: File,
        sessionActive: () -> Boolean,
        pollMs: Long = 1_000L,
        initialDelayMs: Long = 2_000L,
        scanTimeoutMs: Long = 2_000L,
        maxDurationMs: Long = 15 * 60 * 1000L,
        spawn: (String, () -> Unit) -> Unit = { name, body ->
            Thread(body, name).apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
        scanOnce: () -> AudiogameInstaller.PrefixSpeechPatchResult = {
            requireNotNull(context) { "context is required when scanOnce is not supplied" }
            AudiogameInstaller.patchBundledSpeechDllsInPrefix(
                context = context,
                driveC = File(winePrefix, "drive_c"),
                timeoutMs = scanTimeoutMs,
                nowMs = nowMs,
                onStep = { step -> Timber.i("[VoxDeckBridge] bundled speech %s", step) },
            )
        },
    ) {
        val driveC = File(winePrefix, "drive_c")
        if (!driveC.isDirectory) {
            Timber.i("[VoxDeckBridge] bundled speech watcher skipped: %s missing", driveC.absolutePath)
            return
        }
        Timber.i(
            "[VoxDeckBridge] bundled speech watcher armed prefix=%s initialDelay=%dms poll=%dms " +
                "scanTimeout=%dms maxDuration=%dms",
            winePrefix.absolutePath,
            initialDelayMs,
            pollMs,
            scanTimeoutMs,
            maxDurationMs,
        )
        spawn("voxdeck-bundled-speech") {
            val started = nowMs()
            val deadline = started + maxDurationMs
            try {
                Timber.i("[VoxDeckBridge] bundled speech watcher start")
                if (initialDelayMs > 0L) sleepMs(initialDelayMs)
                while (sessionActive() && nowMs() < deadline) {
                    val scanStarted = nowMs()
                    Timber.i("[VoxDeckBridge] bundled speech worker start")
                    var outcome: Result<AudiogameInstaller.PrefixSpeechPatchResult>? = null
                    val worker = Thread({
                        outcome = runCatching { scanOnce() }
                    }, "voxdeck-bundled-scan").apply {
                        isDaemon = true
                        priority = Thread.MIN_PRIORITY
                    }
                    worker.start()
                    worker.join(scanTimeoutMs + 500L)
                    if (worker.isAlive) {
                        worker.interrupt()
                        Timber.w(
                            "[VoxDeckBridge] bundled speech worker hard timeout after %dms; watcher stop",
                            nowMs() - scanStarted,
                        )
                        return@spawn
                    }
                    outcome?.exceptionOrNull()?.let { error ->
                        Timber.w(error, "[VoxDeckBridge] bundled speech scan failed")
                    }
                    val result = outcome?.getOrNull()
                    Timber.i(
                        "[VoxDeckBridge] bundled speech worker end elapsed=%dms dirs=%d found=%d " +
                            "patched=%d timedOut=%b",
                        nowMs() - scanStarted,
                        result?.dirsVisited ?: -1,
                        result?.foundDirs ?: -1,
                        result?.patched ?: 0,
                        result?.timedOut ?: false,
                    )
                    if (result?.timedOut == true) {
                        Timber.w(
                            "[VoxDeckBridge] bundled speech scan hit its %dms budget; backing off",
                            scanTimeoutMs,
                        )
                        sleepMs(pollMs * 5)
                    } else {
                        if (result != null && result.patched > 0) {
                            Timber.i(
                                "[VoxDeckBridge] bundled speech patched %d bundled DLLs",
                                result.patched,
                            )
                        }
                        sleepMs(pollMs)
                    }
                }
                Timber.i(
                    "[VoxDeckBridge] bundled speech watcher stop session=%b elapsed=%dms",
                    sessionActive(),
                    nowMs() - started,
                )
            } catch (_: InterruptedException) {
                Timber.i("[VoxDeckBridge] bundled speech watcher interrupted")
            }
        }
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

    /**
     * Environment for the Wine Access helper process: the speech variables, the game's
     * WINEDEBUG and the display address. X11 always uses the embedded X server's ":0"; Gamescope
     * uses the full Xwayland socket path (plain ":0" cannot connect to Gamescope's Xwayland, and a
     * Wine process or any GUI child then exits with code 1 because winex11.drv cannot open the
     * display). Carrying DISPLAY in the launch environment also records it in startup.log.
     * VOXDECK_WINE_DESKTOP tells the helper to join the session's `shell` virtual desktop after
     * its desktop window exists, instead of letting Wine race a second Default desktop explorer
     * against the 10 s get_desktop_window() timeout (which falls back to the null driver).
     */
    internal fun wineAccessBaseEnvironment(
        envVars: EnvVars?,
        displayServer: String,
        gamescopeX11Display: String = "",
    ): Map<String, String> {
        val result = LinkedHashMap(speechEnvironment(envVars))
        val debug = envVars?.get("WINEDEBUG")?.trim().orEmpty()
        if (debug.isNotEmpty()) result["WINEDEBUG"] = debug
        if (displayServer.equals(GAMESCOPE_DISPLAY_SERVER, ignoreCase = true) && gamescopeX11Display.isNotBlank()) {
            result["DISPLAY"] = gamescopeX11Display
        } else {
            result["DISPLAY"] = X11_DISPLAY
        }
        result[WINE_ACCESS_DESKTOP_ENV] = SESSION_DESKTOP
        return result
    }

    /**
     * Keeps the game's Wine log channels and always adds error-class messages and the SEH,
     * winediag and loaddll channels, so a failed helper launch records Wine's real error and
     * crash backtrace even when the game runs with WINEDEBUG=-all.
     */
    internal fun wineAccessDebugChannels(existing: String): String {
        val tokens = existing.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (tokens.isEmpty()) tokens.add("-all")
        for (channel in listOf("err+all", "+seh", "+winediag", "+loaddll")) {
            if (tokens.none { it.equals(channel, ignoreCase = true) }) tokens.add(channel)
        }
        return tokens.joinToString(",")
    }

    /** Merges KEY=VALUE entries (for example Mali Venus guest env) into an existing environment. */
    internal fun applyEnvironmentEntries(
        base: Map<String, String>,
        entries: List<String>,
    ): Map<String, String> {
        val result = LinkedHashMap(base)
        for (entry in entries) {
            val separator = entry.indexOf('=')
            if (separator > 0) result[entry.substring(0, separator)] = entry.substring(separator + 1)
        }
        return result
    }

    /** Adds the SAPI override only for the current game's installed opt-in recipe. */
    internal fun applySapiOverrideForGame(
        context: Context,
        envVars: EnvVars,
        appId: String,
        container: Container?,
    ): Boolean {
        val gameDir = container?.let { PreInstallSteps.getGameDir(it) }?.takeIf { it.isDirectory }
        return applySapiOverrideForRecipe(
            envVars = envVars,
            recipes = AccessibilityModRecipes.load(context),
            appId = appId,
            gameDir = gameDir,
        )
    }

    internal fun applySapiOverrideForRecipe(
        envVars: EnvVars,
        recipes: List<AccessibilityModRecipe>,
        appId: String,
        gameDir: File?,
    ): Boolean {
        if (!isSapiBridgeEnabledForGame(recipes, appId, gameDir)) return false
        ensureSapiOverride(envVars)
        return true
    }

    internal fun isSapiBridgeEnabledForGame(
        recipes: List<AccessibilityModRecipe>,
        appId: String,
        gameDir: File?,
    ): Boolean {
        if (gameDir == null || !gameDir.isDirectory) return false
        val gameId = runCatching { ContainerUtils.extractGameIdFromContainerId(appId) }.getOrNull() ?: return false
        return recipes.any { recipe ->
            recipe.sapiBridge &&
                recipe.steamAppId > 0 &&
                recipe.steamAppId == gameId &&
                AccessibilityModInstaller.getInstalledRecord(gameDir, recipe.id) != null
        }
    }

    /** Adds VoxDeck's native SAPI override once, keeping all existing DLL overrides in order. */
    internal fun ensureSapiOverride(envVars: EnvVars) {
        val current = envVars.get("WINEDLLOVERRIDES")
        val merged = mergeSapiOverride(current)
        if (merged != current) envVars.put("WINEDLLOVERRIDES", merged)
    }

    internal fun mergeSapiOverride(current: String): String {
        val trimmed = current.trim()
        if (trimmed.isNotEmpty() && hasDllOverride(trimmed, "sapi")) return current
        if (trimmed.isEmpty()) return SAPI_DLL_OVERRIDE
        val separator = if (trimmed.endsWith(";")) "" else ";"
        return "$trimmed$separator$SAPI_DLL_OVERRIDE"
    }

    private fun hasDllOverride(value: String, dll: String): Boolean =
        value.split(';')
            .flatMap { it.substringBefore('=').split(',', ' ', '\t') }
            .map { raw ->
                val base = raw.trim().replace('\\', '/').substringAfterLast('/').removePrefix("*")
                (if (base.endsWith(".dll", ignoreCase = true)) base.dropLast(4) else base).lowercase(Locale.ROOT)
            }
            .any { it == dll.lowercase(Locale.ROOT) }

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
        result["WINEDEBUG"] = wineAccessDebugChannels(result["WINEDEBUG"].orEmpty())
        return result
    }

    internal fun wineAccessDiagnosticFile(winePrefix: File): File =
        File(winePrefix, WINE_ACCESS_DIAGNOSTIC_REL_PATH)

    internal fun wineAccessOutputFile(winePrefix: File): File =
        File(winePrefix, WINE_ACCESS_OUTPUT_REL_PATH)

    /** Session logs kept for earlier launches: startup-<stamp>.log (not startup-output.log). */
    internal fun wineAccessSessionLogFiles(winePrefix: File): List<File> {
        val files = File(winePrefix, WINE_ACCESS_REL_DIR).listFiles { file ->
            file.isFile && file.name.startsWith("startup-") && file.name.endsWith(".log") &&
                file.name != "startup-output.log"
        }
        return files?.sortedBy { it.name } ?: emptyList()
    }

    /** Removes the speech token from captured process output before it is written to disk. */
    internal fun redactWineAccessSecret(text: String, secret: String): String =
        if (secret.isEmpty() || text.isEmpty()) text else text.replace(secret, "[redacted]")

    private fun envSummary(env: Map<String, String>): String {
        val parts = mutableListOf<String>()
        val port = env["VOXDECK_SPEECH_PORT"]
        parts.add("VOXDECK_SPEECH_PORT=" + (port ?: "missing"))
        parts.add("VOXDECK_SPEECH_TOKEN=" + if (env["VOXDECK_SPEECH_TOKEN"].isNullOrEmpty()) "missing" else "present")
        val overrides = env["WINEDLLOVERRIDES"]
        if (!overrides.isNullOrEmpty()) parts.add("WINEDLLOVERRIDES=$overrides")
        val display = env["DISPLAY"]
        parts.add("DISPLAY=" + if (display.isNullOrEmpty()) "missing" else display)
        val desktop = env[WINE_ACCESS_DESKTOP_ENV]
        if (!desktop.isNullOrEmpty()) parts.add("$WINE_ACCESS_DESKTOP_ENV=$desktop")
        val wineDebug = env["WINEDEBUG"]
        if (!wineDebug.isNullOrEmpty()) parts.add("WINEDEBUG=$wineDebug")
        val progress = env[WINE_ACCESS_PROGRESS_ENV]
        if (!progress.isNullOrEmpty()) parts.add("$WINE_ACCESS_PROGRESS_ENV=$progress")
        return parts.joinToString(",")
    }

    private fun singleLineOutput(output: String): String =
        output.replace('\r', ' ').replace('\n', ' ')

    private fun writeWineAccessOutput(winePrefix: File, output: String): Boolean = runCatching {
        val file = wineAccessOutputFile(winePrefix)
        if (output.isEmpty()) {
            file.delete()
            false
        } else {
            file.parentFile?.mkdirs()
            file.writeText(output)
            true
        }
    }.getOrElse {
        Timber.w(it, "[VoxDeckBridge] Could not write Wine Access output log")
        false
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
        execShellStreaming: ((String, Map<String, String>, (String) -> Unit) -> WineAccessExecResult)? = null,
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
                displayServer = displayServer,
                sessionActive = { sessionActive() && launch == launches.get() },
                isWineServerRunning = isWineServerRunning,
                speechEnv = speechEnv,
                execShell = execShell,
                execShellStreaming = execShellStreaming,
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
        displayServer: String = "",
        sessionActive: () -> Boolean,
        isWineServerRunning: () -> Boolean,
        execShell: (String, Map<String, String>) -> WineAccessExecResult,
        execShellStreaming: ((String, Map<String, String>, (String) -> Unit) -> WineAccessExecResult)? = null,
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
            val log = WineAccessSessionLog(winePrefix)
            runCatching {
                log.writeLines(listOfNotNull(
                    "session_log=${log.relativePath}",
                    "status=waiting_for_wineserver",
                    "command=$command",
                    displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
                ))
                val deadline = elapsedMs() + serverTimeoutMs
                while (!isWineServerRunning()) {
                    if (!sessionActive()) return@runCatching
                    if (elapsedMs() > deadline) {
                        val message = "the guest's wineserver did not come up"
                        log.writeLines(listOfNotNull(
                            "status=failed",
                            "command=$command",
                            displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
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
                log.secret = launchEnv["VOXDECK_SPEECH_TOKEN"].orEmpty()
                log.writeLines(listOfNotNull(
                    "status=waiting_for_bridge",
                    "command=$command",
                    displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
                    "port=${bridge.port}",
                    "environment=${envSummary(launchEnv)}",
                ))
                val bridgeDeadline = elapsedMs() + bridgeTimeoutMs
                while (!isBridgeReady(bridge.port)) {
                    if (!sessionActive()) return@runCatching
                    if (elapsedMs() > bridgeDeadline) {
                        val message = "speech bridge not listening on 127.0.0.1:${bridge.port}"
                        log.writeLines(listOfNotNull(
                            "status=failed",
                            "command=$command",
                            displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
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

                log.writeLines(listOfNotNull(
                    "status=starting",
                    "command=$command",
                    displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
                    "port=${bridge.port}",
                    "bridge_ready=true",
                    "environment=${envSummary(launchEnv)}",
                ))
                Timber.i("[VoxDeckBridge] Starting Wine Access: %s (port=%d, env=%s)", command, bridge.port, envSummary(launchEnv))
                var streamed = false
                val result = if (execShellStreaming != null) {
                    streamed = true
                    execShellStreaming.invoke(command, launchEnv) { line -> log.writeOutputLine(line) }
                } else {
                    execShell(command, launchEnv)
                }
                val bridgeState = bridgeDiagnostics()
                val safeOutput = redactWineAccessSecret(result.output, launchEnv["VOXDECK_SPEECH_TOKEN"].orEmpty())
                val savedOutput = writeWineAccessOutput(winePrefix, safeOutput)
                log.writeLines(listOfNotNull(
                    "status=" + if (result.exitCode == 0) "exited" else "failed",
                    "command=$command",
                    displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
                    "port=${bridge.port}",
                    "bridge_ready=true",
                    "environment=${envSummary(launchEnv)}",
                    "exit_code=${result.exitCode}",
                    "output_length=${safeOutput.length}",
                    if (!streamed) "output=${singleLineOutput(safeOutput).ifEmpty { "(none)" }}" else null,
                    if (savedOutput) "output_file=$WINE_ACCESS_OUTPUT_REL_PATH" else null,
                    "bridge_listening=${bridgeState.listening}",
                    "bridge_received_messages=${bridgeState.receivedMessages}",
                    "bridge_wine_access_messages=${bridgeState.wineAccessMessages}",
                    "session_log=${log.relativePath}",
                ))
                Timber.i(
                    "[VoxDeckBridge] Wine Access exited with code %d (bridge messages=%d, log=%s)",
                    result.exitCode,
                    bridgeState.wineAccessMessages,
                    log.relativePath,
                )
            }.onFailure { error ->
                log.writeLines(listOfNotNull(
                    "status=failed",
                    "command=$command",
                    displayServer.takeIf { it.isNotBlank() }?.let { "display_server=$it" },
                    "error=${error.javaClass.simpleName}: ${error.message}",
                ))
                Timber.w(error, "[VoxDeckBridge] Wine Access launch failed")
            }
        }
        return true
    }

    internal fun registerAutoStartAndSapi(winePrefix: File, isWin64: Boolean) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.isFile) {
            Timber.d("[VoxDeckBridge] system.reg not yet created at %s; skipping registry registration", systemReg.absolutePath)
            return
        }
        try {
            WineRegistryEditor(systemReg).use { editor ->
                editor.setCreateKeyIfNotExist(true)
                editor.setStringValue(RUN_REG_KEY, "VoxDeckWineAccess", WINE_ACCESS_WIN_PATH)

                // Registry default values must use null for the unnamed value. Older builds
                // passed "" which wrote a literal empty-named value that COM ignored, leaving
                // Wine's builtin SAPI in place. Clean that value up as prefixes are repaired.
                fun setDefault(key: String, value: String) {
                    editor.removeValue(key, "")
                    editor.setStringValue(key, null, value)
                }

                fun registerSapiComClass(progId: String, clsid: String, description: String) {
                    setDefault("Software\\Classes\\$progId", description)
                    setDefault("Software\\Classes\\$progId\\CLSID", clsid)
                    setDefault("Software\\Classes\\CLSID\\$clsid", description)
                    setDefault("Software\\Classes\\CLSID\\$clsid\\InprocServer32", "C:\\windows\\system32\\sapi.dll")
                    editor.setStringValue("Software\\Classes\\CLSID\\$clsid\\InprocServer32", "ThreadingModel", "Both")
                    if (isWin64) {
                        setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$clsid", description)
                        setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$clsid\\InprocServer32", "C:\\windows\\syswow64\\sapi.dll")
                        editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$clsid\\InprocServer32", "ThreadingModel", "Both")
                    }
                }

                // Register CLSID_SpVoice and ProgID SAPI.SpVoice for SAPI 5 COM and VB6 CreateObject games.
                val spVoiceClsid = "{96749377-3391-11D2-9EE3-00C04F797396}"
                setDefault("Software\\Classes\\SAPI.SpVoice", "VoxDeck SpVoice")
                setDefault("Software\\Classes\\SAPI.SpVoice\\CLSID", spVoiceClsid)
                setDefault("Software\\Classes\\CLSID\\$spVoiceClsid", "VoxDeck SpVoice")
                setDefault("Software\\Classes\\CLSID\\$spVoiceClsid\\InprocServer32", "C:\\windows\\system32\\sapi.dll")
                editor.setStringValue("Software\\Classes\\CLSID\\$spVoiceClsid\\InprocServer32", "ThreadingModel", "Both")
                if (isWin64) {
                    setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid", "VoxDeck SpVoice")
                    setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid\\InprocServer32", "C:\\windows\\syswow64\\sapi.dll")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spVoiceClsid\\InprocServer32", "ThreadingModel", "Both")
                }

                // Register CLSID_SpMemoryStream and ProgID SAPI.SpMemoryStream. Games that render
                // speech into memory to play it themselves (Manamon 2, for one) create this before
                // every Speak; without it they give up and say nothing. The bridge's stream stays
                // empty because the text has already gone to the screen reader.
                val spMemoryStreamClsid = "{5FB7EF7D-DFF4-468A-B6B7-2FCBD188F994}"
                setDefault("Software\\Classes\\SAPI.SpMemoryStream", "VoxDeck SpMemoryStream")
                setDefault("Software\\Classes\\SAPI.SpMemoryStream\\CLSID", spMemoryStreamClsid)
                setDefault("Software\\Classes\\CLSID\\$spMemoryStreamClsid", "VoxDeck SpMemoryStream")
                setDefault("Software\\Classes\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "C:\\windows\\system32\\sapi.dll")
                editor.setStringValue("Software\\Classes\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "ThreadingModel", "Both")
                if (isWin64) {
                    setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid", "VoxDeck SpMemoryStream")
                    setDefault("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "C:\\windows\\syswow64\\sapi.dll")
                    editor.setStringValue("Software\\Classes\\Wow6432Node\\CLSID\\$spMemoryStreamClsid\\InprocServer32", "ThreadingModel", "Both")
                }

                // Register the SAPI DDK token/category/stream classes too, so Prism's SAPI
                // backend creates them from VoxDeck's native sapi.dll instead of Wine's
                // builtin SpObjectTokenCategory/SpStream.
                val spObjectTokenCategoryClsid = "{A910187F-0C7A-45AC-92CC-59EDAFB77B53}"
                val spObjectTokenClsid = "{EF411752-3736-4CB4-9C8C-8EF4CCB58EFE}"
                val spStreamClsid = "{715D9C59-4442-11D2-9605-00C04F8EE628}"
                registerSapiComClass("SAPI.SpObjectTokenCategory", spObjectTokenCategoryClsid, "VoxDeck SpObjectTokenCategory")
                registerSapiComClass("SAPI.SpObjectToken", spObjectTokenClsid, "VoxDeck SpObjectToken")
                registerSapiComClass("SAPI.SpStream", spStreamClsid, "VoxDeck SpStream")

                // Prism enumerates voices through SpObjectTokenCategory before it calls
                // SpVoice. VoxDeck's native category returns this VoxDeck token; keep the
                // registry entry too so fallback paths see the same voice.
                val tokenId = "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Speech\\Voices\\Tokens\\VoxDeck"
                fun registerVoiceToken(root: String) {
                    val voicesKey = "$root\\Microsoft\\Speech\\Voices"
                    val tokenKey = "$voicesKey\\Tokens\\VoxDeck"
                    setDefault(tokenKey, "VoxDeck")
                    editor.setStringValue(tokenKey, "CLSID", spVoiceClsid)
                    editor.setStringValue(tokenKey, "Language", "409")
                    editor.setStringValue(tokenKey, "409", "VoxDeck")
                    val attributes = "$tokenKey\\Attributes"
                    editor.setStringValue(attributes, "Age", "Adult")
                    editor.setStringValue(attributes, "Gender", "Female")
                    editor.setStringValue(attributes, "Language", "409")
                    editor.setStringValue(attributes, "Name", "VoxDeck")
                    editor.setStringValue(attributes, "Vendor", "VoxDeck")
                    editor.setStringValue(voicesKey, "DefaultTokenId", tokenId)
                    editor.setStringValue(voicesKey, "DefaultDefaultTokenId", tokenId)
                }
                registerVoiceToken("Software")
                if (isWin64) registerVoiceToken("Software\\Wow6432Node")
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

/** Creates a new startup-<timestamp>.log for one launch; an existing name gets a -2, -3 suffix. */
private fun createWineAccessSessionLogFile(winePrefix: File): File {
    val dir = File(winePrefix, "drive_c/voxdeck/wine-access")
    dir.mkdirs()
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
    var file = File(dir, "startup-$stamp.log")
    var index = 2
    while (file.exists()) {
        file = File(dir, "startup-${stamp}_$index.log")
        index++
    }
    file.writeText("")
    return file
}

/**
 * Live log of one Wine Access session. Every line is written and flushed at once to startup.log
 * (the latest session) and to this session's own startup-<timestamp>.log. Earlier sessions are
 * kept, and hook/wizard lines appear while the helper is still running instead of only when it
 * exits.
 */
private class WineAccessSessionLog(winePrefix: File) {
    private val lock = Any()
    private val latestFile: File = VoxDeckSpeechBridgeInjector.wineAccessDiagnosticFile(winePrefix)
    val sessionFile: File = createWineAccessSessionLogFile(winePrefix)
    val relativePath: String = "drive_c/voxdeck/wine-access/${sessionFile.name}"

    @Volatile
    var secret: String = ""

    init {
        runCatching {
            latestFile.parentFile?.mkdirs()
            FileOutputStream(latestFile, false).use { it.flush() }
        }.onFailure { Timber.w(it, "[VoxDeckBridge] Could not reset Wine Access diagnostic") }
    }

    fun writeLines(lines: List<String>) {
        if (lines.isEmpty()) return
        val raw = buildString { for (line in lines) append(line).append('\n') }
        writeText(VoxDeckSpeechBridgeInjector.redactWineAccessSecret(raw, secret))
    }

    fun writeOutputLine(line: String) {
        writeText(VoxDeckSpeechBridgeInjector.redactWineAccessSecret(line, secret) + "\n")
    }

    private fun writeText(text: String) {
        synchronized(lock) {
            appendTo(latestFile, text)
            appendTo(sessionFile, text)
        }
    }

    private fun appendTo(file: File, text: String) {
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.flush()
            }
        }.onFailure { Timber.w(it, "[VoxDeckBridge] Could not write Wine Access log %s", file.name) }
    }
}

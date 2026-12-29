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
    private const val RUN_REG_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"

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
        addOnGuestStarted: (Runnable) -> Unit,
        sessionActive: () -> Boolean,
        isWineServerRunning: () -> Boolean,
        execShell: (String) -> Unit,
        spawn: (String, () -> Unit) -> Unit = { name, body ->
            Thread(body, name).apply { isDaemon = true }.start()
        },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
        serverTimeoutMs: Long = 120_000L,
        settleDelayMs: Long = 300L,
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
                execShell = execShell,
                spawn = spawn,
                sleepMs = sleepMs,
                elapsedMs = elapsedMs,
                serverTimeoutMs = serverTimeoutMs,
                settleDelayMs = settleDelayMs,
            )
        })
        return true
    }

    /**
     * Schedules the explicit Wine Access start on a background thread once the guest's Wine
     * server is up. Returns false when Wine Access is not staged. [spawn] defaults to starting a
     * daemon thread, so the game launch never waits for the bridge.
     */
    internal fun scheduleWineAccessLaunch(
        winePrefix: File,
        sessionActive: () -> Boolean,
        isWineServerRunning: () -> Boolean,
        execShell: (String) -> Unit,
        spawn: (String, () -> Unit) -> Unit = { name, body ->
            Thread(body, name).apply { isDaemon = true }.start()
        },
        sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
        serverTimeoutMs: Long = 120_000L,
        settleDelayMs: Long = 300L,
    ): Boolean {
        val command = wineAccessLaunchCommand(winePrefix) ?: return false
        spawn("wine-access-launch") {
            runCatching {
                val deadline = elapsedMs() + serverTimeoutMs
                while (!isWineServerRunning()) {
                    if (!sessionActive()) return@runCatching
                    if (elapsedMs() > deadline) {
                        Timber.w("[VoxDeckBridge] Wine Access not started: the guest's wineserver did not come up")
                        return@runCatching
                    }
                    sleepMs(250L)
                }
                if (settleDelayMs > 0) sleepMs(settleDelayMs)
                if (!sessionActive() || !isWineServerRunning()) return@runCatching
                Timber.i("[VoxDeckBridge] Starting Wine Access: %s", command)
                execShell(command)
                Timber.i("[VoxDeckBridge] Wine Access process exited")
            }.onFailure { Timber.w(it, "[VoxDeckBridge] Wine Access launch failed") }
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

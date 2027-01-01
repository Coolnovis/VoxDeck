package app.gamenative.accessibility.jvpa

import android.content.Context
import java.io.File
import timber.log.Timber

/**
 * RetroArch sound settings stored in `RetroArch/pilote_son.cfg` by upstream
 * `JVPAGames.exe` (and included via `#include "pilote_son.cfg"` in
 * `RetroArch/retroarch.cfg`).
 *
 * `pilote_son.cfg` is listed in upstream `conserver`, so user changes here are
 * automatically preserved across RetroArch updates. VoxDeck also keeps a master
 * copy under `files/VoxDeck/JVPAGames/.voxdeck_pilote_son.cfg` so newly
 * installed JVPA games inherit the user's preferred audio configuration.
 */
data class JvpaSoundSettings(
    val audioDriver: String = DEFAULT_AUDIO_DRIVER,
    val videoVsync: Boolean = DEFAULT_VIDEO_VSYNC,
    val audioLatencyMs: Int = DEFAULT_AUDIO_LATENCY_MS,
    val audioOutRateHz: Int = DEFAULT_AUDIO_OUT_RATE_HZ,
) {
    fun toConfigText(): String = buildString {
        appendLine("# RetroArch sound settings for JVPA games (VoxDeck / JVPAGames)")
        appendLine("audio_driver = \"$audioDriver\"")
        appendLine("video_vsync = \"${if (videoVsync) "true" else "false"}\"")
        appendLine("audio_latency = \"$audioLatencyMs\"")
        appendLine("audio_out_rate = \"$audioOutRateHz\"")
    }

    companion object {
        const val PILOTE_SON_FILENAME = "pilote_son.cfg"
        const val MASTER_FILE_NAME = ".voxdeck_pilote_son.cfg"

        const val DEFAULT_AUDIO_DRIVER = "xaudio"
        const val DEFAULT_VIDEO_VSYNC = false
        const val DEFAULT_AUDIO_LATENCY_MS = 64
        const val DEFAULT_AUDIO_OUT_RATE_HZ = 48000

        val RECOMMENDED = JvpaSoundSettings()

        val AUDIO_DRIVERS: List<Pair<String, String>> = listOf(
            "xaudio" to "XAudio2 (recommended)",
            "wasapi" to "WASAPI (direct Windows driver)",
            "dsound" to "DirectSound (legacy driver)",
        )

        val LATENCY_OPTIONS: List<Pair<Int, String>> = listOf(
            64 to "64 ms (most responsive sound)",
            96 to "96 ms (balanced)",
            128 to "128 ms (if the sound crackles)",
        )

        val SAMPLE_RATE_OPTIONS: List<Pair<Int, String>> = listOf(
            48000 to "48,000 Hz (recommended)",
            44100 to "44,100 Hz",
        )

        val SYNC_OPTIONS: List<Pair<Boolean, String>> = listOf(
            false to "Sync to audio (recommended, steady sound)",
            true to "Sync to screen (VSync)",
        )

        fun driverLabel(code: String): String =
            AUDIO_DRIVERS.firstOrNull { it.first.equals(code, ignoreCase = true) }?.second ?: code

        fun latencyLabel(ms: Int): String =
            LATENCY_OPTIONS.firstOrNull { it.first == ms }?.second ?: "$ms ms"

        fun sampleRateLabel(hz: Int): String =
            SAMPLE_RATE_OPTIONS.firstOrNull { it.first == hz }?.second ?: "$hz Hz"

        fun syncLabel(vsync: Boolean): String =
            SYNC_OPTIONS.first { it.first == vsync }.second

        fun parse(text: String): JvpaSoundSettings {
            var driver = DEFAULT_AUDIO_DRIVER
            var vsync = DEFAULT_VIDEO_VSYNC
            var latency = DEFAULT_AUDIO_LATENCY_MS
            var rate = DEFAULT_AUDIO_OUT_RATE_HZ

            for (rawLine in text.lineSequence()) {
                val line = rawLine.substringBefore('#').trim()
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val key = line.substring(0, eq).trim().lowercase()
                val value = line.substring(eq + 1).trim().trim('"', '\'')
                when (key) {
                    "audio_driver" -> if (value.isNotEmpty()) driver = value.lowercase()
                    "video_vsync" -> vsync = value.equals("true", ignoreCase = true)
                    "audio_latency" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { latency = it }
                    "audio_out_rate" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { rate = it }
                }
            }
            return JvpaSoundSettings(
                audioDriver = driver,
                videoVsync = vsync,
                audioLatencyMs = latency,
                audioOutRateHz = rate,
            )
        }

        fun load(context: Context): JvpaSoundSettings = loadFromRoot(JvpaInstaller.gamesRootDir(context))

        internal fun loadFromRoot(gamesRootDir: File): JvpaSoundSettings {
            val master = File(gamesRootDir, MASTER_FILE_NAME)
            if (master.isFile) {
                runCatching { return parse(master.readText(Charsets.UTF_8)) }
            }
            // Fall back to the first installed JVPA game's RetroArch/pilote_son.cfg if present.
            val existing = gamesRootDir.listFiles()
                ?.filter { it.isDirectory }
                ?.sortedBy { it.name.lowercase() }
                ?.map { File(it, "RetroArch/$PILOTE_SON_FILENAME") }
                ?.firstOrNull { it.isFile }
            if (existing != null) {
                runCatching { return parse(existing.readText(Charsets.UTF_8)) }
            }
            return RECOMMENDED
        }

        /**
         * Persists [settings] as the JVPA master sound profile and writes
         * `RetroArch/pilote_son.cfg` into every installed JVPA game folder.
         * Returns the number of installed game folders updated.
         */
        fun saveAndApplyAll(context: Context, settings: JvpaSoundSettings): Int =
            saveAndApplyToRoot(JvpaInstaller.gamesRootDir(context), settings)

        internal fun saveAndApplyToRoot(gamesRootDir: File, settings: JvpaSoundSettings): Int {
            gamesRootDir.mkdirs()
            val configText = settings.toConfigText()
            runCatching {
                File(gamesRootDir, MASTER_FILE_NAME).writeText(configText, Charsets.UTF_8)
            }.onFailure { e ->
                Timber.w(e, "[VoxDeckJVPA] Could not write master sound config")
            }

            var applied = 0
            val children = gamesRootDir.listFiles()?.filter { it.isDirectory } ?: return 0
            for (dir in children) {
                val retroDir = File(dir, "RetroArch")
                if (!retroDir.isDirectory) continue
                runCatching {
                    File(retroDir, PILOTE_SON_FILENAME).writeText(configText, Charsets.UTF_8)
                    applied++
                }.onFailure { e ->
                    Timber.w(e, "[VoxDeckJVPA] Could not write pilote_son.cfg in %s", retroDir)
                }
            }
            return applied
        }

        /**
         * Applies the user's saved master sound settings (if any) to a newly
         * installed JVPA game folder so new games inherit the user's choices.
         */
        fun applySavedToGameDirIfConfigured(context: Context, gameInstallDir: File) {
            val master = File(JvpaInstaller.gamesRootDir(context), MASTER_FILE_NAME)
            if (!master.isFile) return
            val retroDir = File(gameInstallDir, "RetroArch")
            if (!retroDir.isDirectory) return
            runCatching {
                val settings = parse(master.readText(Charsets.UTF_8))
                File(retroDir, PILOTE_SON_FILENAME).writeText(settings.toConfigText(), Charsets.UTF_8)
            }.onFailure { e ->
                Timber.w(e, "[VoxDeckJVPA] Could not apply saved sound settings to %s", gameInstallDir)
            }
        }
    }
}

package app.gamenative.accessibility.jvpa

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.gamenative.accessibility.agm.AudiogameRecipe
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Console family whose BIOS file a JVPA game requires. */
enum class JvpaBiosConsole(val label: String) {
    PS1("PlayStation 1"),
    PS2("PlayStation 2"),
}

/** BIOS requirements for a JVPA package, matching the upstream launcher scripts. */
data class JvpaBiosSpec(
    val gameId: String,
    val consoles: Set<JvpaBiosConsole>,
    /** Expected canonical PS1 BIOS filenames (e.g. `scph5501.bin`), empty for PS2-only games. */
    val preferredPs1Files: List<String> = emptyList(),
)

/** Outcome of placing one BIOS file into a game's `system/` or `system/pcsx2/bios/` directory. */
sealed interface JvpaBiosPlacement {
    data class Placed(
        val console: JvpaBiosConsole,
        val targetRelativePath: String,
        val targetFileName: String,
        val recognized: Boolean,
    ) : JvpaBiosPlacement

    data class Rejected(val reason: String) : JvpaBiosPlacement
}

/**
 * PlayStation 1 & PlayStation 2 BIOS specifications and placement helpers.
 *
 * Mirrors the exact paths and MD5 table from the upstream JVPA launchers:
 * - PS1 (`mednafen_psx_libretro.dll`): `<gameFolder>/system/scph5500.bin` (JP),
 *   `scph5501.bin` (US), `scph5502.bin` (EU), recognized by MD5.
 * - PS2 (`pcsx2_libretro.dll`): `<gameFolder>/system/pcsx2/bios/<file>` (~4 MB BIOS dump).
 */
object JvpaBiosSpecs {
    val PS1_MD5_TO_CANONICAL: Map<String, String> = mapOf(
        "8dd7d5296a650fac7319bce665a6a53c" to "scph5500.bin", // Japan (Final Bout)
        "490f666e1afb15b7362b406ed1cea246" to "scph5501.bin", // USA (Tekken, Digimon, FF VIII/IX EN)
        "32736f17079d0b2b7024407c39bd3050" to "scph5502.bin", // Europe (FF VII/VIII/IX PAL)
    )

    val all: List<JvpaBiosSpec> = listOf(
        JvpaBiosSpec(
            gameId = "ffcollection",
            consoles = setOf(JvpaBiosConsole.PS1, JvpaBiosConsole.PS2),
            preferredPs1Files = listOf("scph5501.bin", "scph5502.bin"),
        ),
        JvpaBiosSpec(
            gameId = "dragonball",
            consoles = setOf(JvpaBiosConsole.PS1),
            preferredPs1Files = listOf("scph5500.bin"),
        ),
        JvpaBiosSpec(
            gameId = "tekken",
            consoles = setOf(JvpaBiosConsole.PS1),
            preferredPs1Files = listOf("scph5501.bin"),
        ),
        JvpaBiosSpec(
            gameId = "digimon",
            consoles = setOf(JvpaBiosConsole.PS1),
            preferredPs1Files = listOf("scph5501.bin"),
        ),
        JvpaBiosSpec(
            gameId = "monkey",
            consoles = setOf(JvpaBiosConsole.PS2),
        ),
        JvpaBiosSpec(
            gameId = "r2r",
            consoles = setOf(JvpaBiosConsole.PS2),
        ),
    )

    fun forGame(gameId: String): JvpaBiosSpec? = all.firstOrNull { it.gameId == gameId }
}

object JvpaBios {
    private val BIOS_EXTENSIONS = setOf("bin", "rom", "rom0", "nvm", "mec")
    private const val PS1_BIOS_SIZE_BYTES = 512 * 1024L // 524,288 bytes
    private const val PS2_MIN_SIZE_BYTES = 2 * 1024 * 1024L
    private const val PS2_MAX_SIZE_BYTES = 8 * 1024 * 1024L
    private const val MAX_ZIP_ENTRY_BYTES = 16 * 1024 * 1024L

    fun ps1BiosDir(gameFolder: File): File = File(gameFolder, "system")
    fun ps2BiosDir(gameFolder: File): File = File(gameFolder, "system/pcsx2/bios")

    fun md5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Returns PS1 BIOS filenames currently present under `<gameFolder>/system/`. */
    fun presentPs1Bios(gameFolder: File): List<String> {
        val dir = ps1BiosDir(gameFolder)
        val canonicalNames = JvpaBiosSpecs.PS1_MD5_TO_CANONICAL.values.toSet()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.lowercase(Locale.ROOT) in canonicalNames }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    /** Returns PS2 BIOS filenames currently present under `<gameFolder>/system/pcsx2/bios/`. */
    fun presentPs2Bios(gameFolder: File): List<String> {
        val dir = ps2BiosDir(gameFolder)
        return dir.listFiles()
            ?.filter { it.isFile && isLikelyPs2BiosFile(it.name, it.length()) }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    fun isLikelyPs2BiosFile(fileName: String, sizeBytes: Long): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in BIOS_EXTENSIONS) return false
        return sizeBytes in PS2_MIN_SIZE_BYTES..PS2_MAX_SIZE_BYTES
    }

    /** Human-readable status line for a JVPA game card. */
    fun statusSummary(gameFolder: File, spec: JvpaBiosSpec): String {
        val parts = mutableListOf<String>()
        if (JvpaBiosConsole.PS1 in spec.consoles) {
            val present = presentPs1Bios(gameFolder)
            if (present.isNotEmpty()) {
                parts += "PS1 BIOS ready (${present.joinToString(", ")})"
            } else {
                val hint = spec.preferredPs1Files.joinToString(" / ")
                parts += if (hint.isNotEmpty()) "PS1 BIOS needed ($hint)" else "PS1 BIOS needed"
            }
        }
        if (JvpaBiosConsole.PS2 in spec.consoles) {
            val present = presentPs2Bios(gameFolder)
            parts += if (present.isNotEmpty()) {
                "PS2 BIOS ready (${present.joinToString(", ")})"
            } else {
                "PS2 BIOS needed"
            }
        }
        return parts.joinToString("; ")
    }

    /**
     * Classifies raw BIOS bytes (not a zip) into (console, targetFileName, recognized).
     * Returns null when the file does not look like a PS1 or PS2 BIOS for [allowedConsoles].
     */
    internal fun classifyBiosPayload(
        sourceName: String,
        bytes: ByteArray,
        allowedConsoles: Set<JvpaBiosConsole>,
    ): Triple<JvpaBiosConsole, String, Boolean>? {
        val md5 = md5Hex(bytes)
        val knownPs1 = JvpaBiosSpecs.PS1_MD5_TO_CANONICAL[md5]
        if (knownPs1 != null && JvpaBiosConsole.PS1 in allowedConsoles) {
            return Triple(JvpaBiosConsole.PS1, knownPs1, true)
        }

        val cleanName = File(sourceName.replace('\\', '/')).name
        val lowerName = cleanName.lowercase(Locale.ROOT)
        val ext = lowerName.substringAfterLast('.', "")
        if (ext !in BIOS_EXTENSIONS) return null

        if (JvpaBiosConsole.PS2 in allowedConsoles && bytes.size.toLong() in PS2_MIN_SIZE_BYTES..PS2_MAX_SIZE_BYTES) {
            return Triple(JvpaBiosConsole.PS2, cleanName, true)
        }

        if (JvpaBiosConsole.PS1 in allowedConsoles && bytes.size.toLong() == PS1_BIOS_SIZE_BYTES) {
            val targetName = if (lowerName in JvpaBiosSpecs.PS1_MD5_TO_CANONICAL.values) {
                lowerName
            } else {
                cleanName
            }
            return Triple(JvpaBiosConsole.PS1, targetName, false)
        }

        // For a single-console spec with an explicit BIOS filename, still allow placement with a checksum note.
        if (allowedConsoles.size == 1 && lowerName.startsWith("scph")) {
            val console = allowedConsoles.single()
            return Triple(console, cleanName, false)
        }

        return null
    }

    /**
     * Reads a BIOS payload from [openStream]; if [sourceName] is a `.zip`,
     * extracts the first matching BIOS entry inside it.
     */
    internal fun extractBiosBytes(
        sourceName: String,
        allowedConsoles: Set<JvpaBiosConsole>,
        openStream: () -> InputStream,
    ): Pair<String, ByteArray>? {
        if (!sourceName.lowercase(Locale.ROOT).endsWith(".zip")) {
            val bytes = openStream().use { readBounded(it, MAX_ZIP_ENTRY_BYTES) } ?: return null
            return sourceName to bytes
        }
        openStream().use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zis ->
                var fallback: Pair<String, ByteArray>? = null
                while (true) {
                    val entry = zis.nextEntry ?: break
                    try {
                        if (entry.isDirectory) continue
                        val baseName = entry.name.replace('\\', '/').substringAfterLast('/')
                        val ext = baseName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext !in BIOS_EXTENSIONS) continue
                        val bytes = readBounded(zis, MAX_ZIP_ENTRY_BYTES) ?: continue
                        val classified = classifyBiosPayload(baseName, bytes, allowedConsoles)
                        if (classified != null && classified.third) {
                            return baseName to bytes
                        }
                        if (classified != null && fallback == null) {
                            fallback = baseName to bytes
                        }
                    } finally {
                        zis.closeEntry()
                    }
                }
                return fallback
            }
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Places a BIOS file (or `.zip` containing a BIOS) into [gameFolder]'s
     * `system/` (PS1) or `system/pcsx2/bios/` (PS2) directory.
     */
    fun placeBios(
        spec: JvpaBiosSpec,
        gameFolder: File,
        sourceName: String,
        openStream: () -> InputStream,
    ): JvpaBiosPlacement {
        val extracted = try {
            extractBiosBytes(sourceName, spec.consoles, openStream)
        } catch (_: Exception) {
            return JvpaBiosPlacement.Rejected("the selected file could not be read")
        } ?: return JvpaBiosPlacement.Rejected(
            "that file is not a recognized ${spec.consoles.joinToString(" or ") { it.label }} BIOS",
        )

        val (entryName, bytes) = extracted
        val classified = classifyBiosPayload(entryName, bytes, spec.consoles)
            ?: return JvpaBiosPlacement.Rejected(
                "that file does not match a ${spec.consoles.joinToString(" or ") { it.label }} BIOS",
            )

        val (console, targetName, recognized) = classified
        val targetDir = when (console) {
            JvpaBiosConsole.PS1 -> ps1BiosDir(gameFolder)
            JvpaBiosConsole.PS2 -> ps2BiosDir(gameFolder)
        }
        targetDir.mkdirs()
        val targetFile = File(targetDir, targetName)
        val temp = File(targetDir, ".voxdeck-bios-import.tmp")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(targetFile)) {
                temp.copyTo(targetFile, overwrite = true)
                temp.delete()
            }
        } catch (_: Exception) {
            temp.delete()
            return JvpaBiosPlacement.Rejected("could not save BIOS file to game folder")
        }

        val relPath = when (console) {
            JvpaBiosConsole.PS1 -> "system/$targetName"
            JvpaBiosConsole.PS2 -> "system/pcsx2/bios/$targetName"
        }
        return JvpaBiosPlacement.Placed(
            console = console,
            targetRelativePath = relPath,
            targetFileName = targetName,
            recognized = recognized,
        )
    }

    /**
     * Imports a single user-picked BIOS file (or zip) for one game [recipe].
     */
    suspend fun importBiosForGame(
        context: Context,
        recipe: AudiogameRecipe,
        uri: Uri,
    ): String = withContext(Dispatchers.IO) {
        val spec = JvpaBiosSpecs.forGame(recipe.id)
            ?: return@withContext "${recipe.name} does not need a PlayStation BIOS."
        val gameFolder = JvpaRom.gameFolder(JvpaInstaller.gameInstallDir(context, recipe), recipe)
        val sourceName = displayName(context, uri) ?: "bios.bin"
        val placement = placeBios(spec, gameFolder, sourceName) {
            context.contentResolver.openInputStream(uri)
                ?: throw IOException("Picker returned an unreadable file")
        }
        when (placement) {
            is JvpaBiosPlacement.Placed ->
                if (placement.recognized) {
                    "${placement.console.label} BIOS imported for ${recipe.name}: ${placement.targetFileName}."
                } else {
                    "BIOS copied into ${recipe.name} as ${placement.targetRelativePath}, but its checksum was not recognized."
                }
            is JvpaBiosPlacement.Rejected ->
                "Could not import BIOS for ${recipe.name}: ${placement.reason}."
        }
    }

    /**
     * Imports one user-picked PS1 or PS2 BIOS file (or zip) into EVERY installed
     * JVPA game that uses that console's BIOS.
     */
    suspend fun importBiosForAllInstalledGames(
        context: Context,
        recipes: List<AudiogameRecipe>,
        uri: Uri,
    ): String = withContext(Dispatchers.IO) {
        val installedWithBios = recipes
            .filter { JvpaInstaller.isInstalled(context, it) }
            .mapNotNull { recipe -> JvpaBiosSpecs.forGame(recipe.id)?.let { recipe to it } }
        if (installedWithBios.isEmpty()) {
            return@withContext "No installed JVPA PlayStation games need a BIOS yet. Install a PlayStation game first."
        }
        val sourceName = displayName(context, uri) ?: "bios.bin"
        val allConsoles = setOf(JvpaBiosConsole.PS1, JvpaBiosConsole.PS2)
        val extracted = try {
            extractBiosBytes(sourceName, allConsoles) {
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Picker returned an unreadable file")
            }
        } catch (_: Exception) {
            return@withContext "Could not read the selected BIOS file."
        } ?: return@withContext "That file is not a recognized PlayStation 1 or PlayStation 2 BIOS."

        val (entryName, bytes) = extracted
        val classified = classifyBiosPayload(entryName, bytes, allConsoles)
            ?: return@withContext "That file is not a recognized PlayStation 1 or PlayStation 2 BIOS."

        val (console, targetName, _) = classified
        val matchingGames = installedWithBios.filter { (_, spec) -> console in spec.consoles }
        if (matchingGames.isEmpty()) {
            return@withContext "Detected a ${console.label} BIOS ($targetName), but no installed JVPA game uses ${console.label}."
        }

        val updatedNames = mutableListOf<String>()
        for ((recipe, spec) in matchingGames) {
            val gameFolder = JvpaRom.gameFolder(JvpaInstaller.gameInstallDir(context, recipe), recipe)
            val result = placeBios(spec, gameFolder, entryName) { ByteArrayInputStream(bytes) }
            if (result is JvpaBiosPlacement.Placed) {
                updatedNames += recipe.name
            }
        }
        if (updatedNames.isEmpty()) {
            "Could not copy $targetName into any installed JVPA game."
        } else {
            "${console.label} BIOS ($targetName) imported into ${updatedNames.size} " +
                "game${if (updatedNames.size == 1) "" else "s"}: ${updatedNames.joinToString(", ")}."
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (_: Exception) {
        null
    }
}

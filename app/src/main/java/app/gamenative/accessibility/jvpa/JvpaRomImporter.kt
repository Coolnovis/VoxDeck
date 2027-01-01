package app.gamenative.accessibility.jvpa

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.gamenative.accessibility.agm.AudiogameRecipe
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Storage Access Framework glue for JVPA ROM imports.
 *
 * ROMs live in shared storage, where reading through java.io.File hits
 * MediaProvider EACCES on modern Android — so every read here goes through
 * the ContentResolver with the URI the system picker handed back, and only
 * the final copy lands in the game's own (app-private) ROM folder.
 */
object JvpaRomImporter {

    /** Imports one user-picked ROM file for [recipe]. Returns a user-facing result message. */
    suspend fun importRom(context: Context, recipe: AudiogameRecipe, uri: Uri): String =
        withContext(Dispatchers.IO) {
            val spec = JvpaRomSpecs.forGame(recipe.id)
                ?: return@withContext "${recipe.name} does not use ROM files."
            val gameFolder = JvpaRom.gameFolder(JvpaInstaller.gameInstallDir(context, recipe), recipe)
            val sourceName = displayName(context, uri) ?: "rom"
            val placement = JvpaRom.placeRom(spec, gameFolder, sourceName) {
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Picker returned an unreadable file")
            }
            messageFor(recipe, placement)
        }

    /**
     * Scans one user-picked folder and files every ROM that can be attributed
     * to an installed JVPA game into that game's ROM folder. Files that
     * cannot be attributed with confidence are counted and skipped, never
     * guessed. Returns a user-facing summary message.
     */
    suspend fun importRomsFromFolder(
        context: Context,
        recipes: List<AudiogameRecipe>,
        treeUri: Uri,
    ): String = withContext(Dispatchers.IO) {
        val installed = recipes.filter { JvpaInstaller.isInstalled(context, it) }
        if (installed.isEmpty()) {
            return@withContext "No JVPA games are installed yet. Install a game first, then import its ROMs."
        }
        val specsByGame = installed.mapNotNull { recipe ->
            JvpaRomSpecs.forGame(recipe.id)?.let { recipe to it }
        }
        val biosSpecsByGame = installed.mapNotNull { recipe ->
            JvpaBiosSpecs.forGame(recipe.id)?.let { recipe to it }
        }
        if (specsByGame.isEmpty() && biosSpecsByGame.isEmpty()) {
            return@withContext "The installed JVPA games do not use ROM or BIOS files."
        }
        val specs = specsByGame.map { it.second }
        val placed = mutableListOf<String>()
        val placedBios = mutableListOf<String>()
        var skipped = 0
        try {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocumentId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val documentId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mimeType = cursor.getString(2)
                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

                    // Check for PS1 / PS2 BIOS files first (so e.g. scph5501.bin in a ROM folder
                    // goes into system/ instead of being skipped as an ambiguous .bin).
                    if (biosSpecsByGame.isNotEmpty() && isBiosCandidateName(name)) {
                        val allConsoles = biosSpecsByGame.flatMapTo(HashSet()) { it.second.consoles }
                        val biosExtracted = runCatching {
                            JvpaBios.extractBiosBytes(name, allConsoles) {
                                context.contentResolver.openInputStream(documentUri)
                                    ?: throw IOException("Unreadable BIOS")
                            }
                        }.getOrNull()
                        val classified = biosExtracted?.let { (entryName, bytes) ->
                            JvpaBios.classifyBiosPayload(entryName, bytes, allConsoles)?.let { c ->
                                if (c.third) Triple(entryName, bytes, c) else null
                            }
                        }
                        if (classified != null) {
                            val (entryName, bytes, info) = classified
                            var copiedAny = false
                            for ((recipe, biosSpec) in biosSpecsByGame) {
                                if (info.first !in biosSpec.consoles) continue
                                val gameFolder = JvpaRom.gameFolder(JvpaInstaller.gameInstallDir(context, recipe), recipe)
                                val res = JvpaBios.placeBios(biosSpec, gameFolder, entryName) {
                                    java.io.ByteArrayInputStream(bytes)
                                }
                                if (res is JvpaBiosPlacement.Placed) copiedAny = true
                            }
                            if (copiedAny) {
                                placedBios += "${info.first.label} BIOS (${info.second})"
                                continue
                            }
                        }
                    }

                    if (specs.none { it.acceptsExtension(name) }) {
                        skipped++
                        continue
                    }
                    val crc = try {
                        context.contentResolver.openInputStream(documentUri)?.use { JvpaRom.crc32Hex(it) }
                    } catch (e: Exception) {
                        Timber.w(e, "[VoxDeckJVPA] Could not read %s during ROM folder scan", name)
                        null
                    }
                    val spec = crc?.let { JvpaRom.matchSpec(specs, name, it) }
                    val recipe = spec?.let { s -> specsByGame.firstOrNull { it.second == s }?.first }
                    if (spec == null || recipe == null) {
                        skipped++
                        continue
                    }
                    val gameFolder = JvpaRom.gameFolder(JvpaInstaller.gameInstallDir(context, recipe), recipe)
                    val placement = JvpaRom.placeRom(spec, gameFolder, name) {
                        context.contentResolver.openInputStream(documentUri)
                            ?: throw IOException("Picker returned an unreadable file")
                    }
                    if (placement is JvpaRomPlacement.Placed) {
                        placed += "${recipe.name}: ${placement.targetName}"
                    } else {
                        skipped++
                    }
                }
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckJVPA] ROM folder import failed")
            return@withContext "That folder could not be read. Pick the folder that holds your ROM files."
        }
        buildString {
            if (placed.isEmpty() && placedBios.isEmpty()) {
                append("No ROMs or BIOS files in that folder matched an installed JVPA game.")
            } else {
                if (placed.isNotEmpty()) {
                    append("Imported ${placed.size} ROM")
                    if (placed.size != 1) append('s')
                    append(": ")
                    append(placed.joinToString("; "))
                    append('.')
                }
                if (placedBios.isNotEmpty()) {
                    if (isNotEmpty()) append(' ')
                    append("Imported ")
                    append(placedBios.joinToString(", "))
                    append('.')
                }
            }
            if (skipped > 0) {
                append(" $skipped file")
                if (skipped != 1) append('s')
                append(" skipped — use a game's Import ROM or Import BIOS button for those.")
            }
        }
    }

    private fun isBiosCandidateName(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        return ext in setOf("bin", "rom", "rom0", "nvm", "mec") ||
            (ext == "zip" && (lower.contains("bios") || lower.contains("scph")))
    }

    private fun messageFor(recipe: AudiogameRecipe, placement: JvpaRomPlacement): String =
        when (placement) {
            is JvpaRomPlacement.Placed ->
                if (placement.recognized) {
                    "ROM imported for ${recipe.name}: ${placement.targetName}. The game is ready to play."
                } else {
                    "ROM copied into ${recipe.name} as ${placement.targetName}, but its checksum " +
                        "does not match the dump JVPA expects, so the game may not recognize it."
                }
            is JvpaRomPlacement.Rejected ->
                "Could not import that file for ${recipe.name}: ${placement.reason}."
        }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (e: Exception) {
        null
    }
}

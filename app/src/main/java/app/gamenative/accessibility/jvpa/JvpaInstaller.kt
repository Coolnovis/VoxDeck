package app.gamenative.accessibility.jvpa

import android.content.Context
import app.gamenative.PrefManager
import app.gamenative.accessibility.agm.AudiogameInstaller
import app.gamenative.accessibility.agm.AudiogameRecipe
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.CustomGameScanner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Installs, updates, and uninstalls JVPA Games packages in VoxDeck.
 *
 * Unlike generic Audiogame Manager packages, JVPA titles share a 225 MB
 * RetroArch dependency (`emulateurs/RetroArch.zip`) and ship user-editable
 * files listed in `catalogue.json`'s `conserver` array (ROMs, saves, states,
 * BIOS files, `pilote_son.cfg`, `volume.ini`, etc.). This installer therefore:
 * - Caches `RetroArch.zip` once under `cacheDir/voxdeck-jvpa/_shared/` and
 *   reuses it whenever the server's ETag / Last-Modified has not changed.
 * - On updates, downloads and extracts only the archives that actually changed,
 *   preserving every `conserver` user file and cleanly replacing `RetroArch/`
 *   so stale cores or scripts from older builds do not linger.
 * - Always re-patches `RetroArch/nvdaControllerClient64.dll` with VoxDeck's
 *   speech bridge and refreshes `.voxdeck_launcher`.
 * - Records server HTTP metadata in `.voxdeck_jvpa_versions.json` inside each
 *   game folder so future opens detect both game and RetroArch updates.
 */
object JvpaInstaller {

    const val COLLECTION_DIR_NAME = "JVPAGames"
    const val CACHE_DIR_NAME = "voxdeck-jvpa"
    const val RETROARCH_BATCH_ID = "_jvpa_retroarch_update"
    const val UPDATE_ALL_BATCH_ID = "_jvpa_update_all"

    fun gamesRootDir(context: Context): File =
        AudiogameInstaller.gamesRootDir(context, COLLECTION_DIR_NAME)

    fun gameInstallDir(context: Context, recipe: AudiogameRecipe): File =
        AudiogameInstaller.gameInstallDir(context, recipe, COLLECTION_DIR_NAME)

    fun isInstalled(context: Context, recipe: AudiogameRecipe): Boolean =
        AudiogameInstaller.isInstalled(context, recipe, COLLECTION_DIR_NAME)

    fun isJvpaGameFolder(context: Context, folderPath: String): Boolean {
        val internalRoot = gamesRootDir(context).absolutePath.trimEnd('/') + "/"
        if (folderPath.startsWith(internalRoot)) return true
        val legacyExt = context.getExternalFilesDir(null)?.let {
            File(it, "VoxDeck/$COLLECTION_DIR_NAME").absolutePath.trimEnd('/') + "/"
        }
        return legacyExt != null && folderPath.startsWith(legacyExt)
    }

    suspend fun install(
        context: Context,
        recipe: AudiogameRecipe,
        forceReinstall: Boolean = false,
        onProgress: (status: String) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        if (recipe.downloads.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("This recipe requires manual game files."))
        }

        val wasInstalled = isInstalled(context, recipe)
        val targetDir = gameInstallDir(context, recipe).apply { mkdirs() }
        val gameCacheDir = File(context.cacheDir, "$CACHE_DIR_NAME/${recipe.id}").apply { mkdirs() }
        val sharedCacheDir = JvpaUpdateManager.sharedCacheDir(context)
        val conserverPatterns = JvpaCatalog.loadConserverPatterns(context)
        val recordedVersions = JvpaUpdateManager.readInstalledVersions(targetDir).toMutableMap()

        try {
            var anyExtracted = false
            val totalDownloads = recipe.downloads.size

            recipe.downloads.forEachIndexed { idx, url ->
                val isRetro = JvpaUpdateManager.isRetroArchUrl(url)
                val isShared = JvpaUpdateManager.isSharedDependencyUrl(url)
                val fileName = AudiogameInstaller.filenameForUrl(url, "${recipe.id}_$idx.zip")
                val destArchive = if (isShared) File(sharedCacheDir, fileName) else File(gameCacheDir, fileName)

                val remoteProbe = runCatching { JvpaUpdateManager.remoteProber(url) }.getOrNull()
                val alreadyPresent = if (isRetro) {
                    File(targetDir, "RetroArch/retroarch.exe").isFile
                } else {
                    wasInstalled
                }
                val fallbackMtime = if (isRetro) {
                    JvpaUpdateManager.retroArchExeMtime(targetDir)
                } else {
                    JvpaUpdateManager.launcherFileMtime(targetDir, recipe)
                }
                val needsUpdate = forceReinstall || !alreadyPresent ||
                    JvpaUpdateManager.isUpdateAvailable(
                        installed = recordedVersions[url],
                        remote = remoteProbe,
                        fallbackLocalMtimeMs = fallbackMtime,
                    )

                if (!needsUpdate) {
                    // Record remote metadata if missing on a legacy up-to-date install so future checks are exact.
                    if (recordedVersions[url] == null && remoteProbe != null) {
                        recordedVersions[url] = remoteProbe
                    }
                    Timber.i("[VoxDeckJVPA] Skipping unchanged archive %s for %s", fileName, recipe.id)
                    return@forEachIndexed
                }

                val label = if (isRetro) "RetroArch" else recipe.name

                // For updates of an existing installation, try lightweight file-level delta update first.
                val deltaCacheDir = if (isShared) File(sharedCacheDir, "delta") else null
                val appliedDelta = if (alreadyPresent && !forceReinstall) {
                    JvpaDeltaUpdater.tryApplyDeltaUpdate(
                        zipUrl = url,
                        remoteProbe = remoteProbe,
                        targetDir = targetDir,
                        conserverPatterns = conserverPatterns,
                        sharedDeltaCacheDir = deltaCacheDir,
                        label = label,
                        onProgress = onProgress,
                    )
                } else {
                    null
                }

                if (appliedDelta != null) {
                    recordedVersions[url] = appliedDelta
                    anyExtracted = true
                    return@forEachIndexed
                }

                onProgress("Downloading $label (${idx + 1} of $totalDownloads)")
                val (archiveFile, downloadedMeta) = JvpaUpdateManager.ensureArchiveDownloaded(
                    url = url,
                    destFile = destArchive,
                    reuseIfFresh = true,
                    remoteProbe = remoteProbe,
                ) { pct ->
                    if (pct % 25 == 0) {
                        onProgress("Downloading $label, $pct percent")
                    }
                }

                onProgress("Extracting ${archiveFile.name}")
                if (isRetro) {
                    JvpaUpdateManager.extractRetroArchCleanly(archiveFile, targetDir, conserverPatterns)
                } else {
                    JvpaUpdateManager.extractGameZipPreservingConserver(archiveFile, targetDir, conserverPatterns)
                }
                recordedVersions[url] = downloadedMeta
                anyExtracted = true
            }

            if (recipe.id == "sor") {
                val migrated = JvpaUpdateManager.migrateLegacyStreetsOfRageIfNeeded(
                    gamesRootDir(context),
                    targetDir,
                )
                if (migrated > 0) {
                    Timber.i("[VoxDeckJVPA] Migrated %d legacy Streets of Rage file(s) into sor", migrated)
                }
            }

            // Inherit the user's saved RetroArch sound settings on fresh installs.
            if (!wasInstalled) {
                JvpaSoundSettings.applySavedToGameDirIfConfigured(context, targetDir)
            }

            // Always ensure VoxDeck's native speech bridge replaces RetroArch/nvdaControllerClient64.dll.
            val patchedSpeechDlls = AudiogameInstaller.patchBundledSpeechDlls(context, targetDir)
            if (patchedSpeechDlls > 0) {
                Timber.i(
                    "[VoxDeckJVPA] Patched %d bundled speech DLL(s) for %s in %s",
                    patchedSpeechDlls,
                    recipe.id,
                    targetDir.absolutePath,
                )
            }

            // Refresh the launcher hint so updated executables (or renames) are picked up cleanly.
            val launcherRel = AudiogameInstaller.resolveLauncherRelativePath(targetDir, recipe)
            if (launcherRel != null) {
                runCatching {
                    File(targetDir, AudiogameInstaller.LAUNCHER_HINT_FILE).writeText(launcherRel)
                }
            }

            JvpaUpdateManager.writeInstalledVersions(targetDir, recordedVersions)

            val doneMsg = when {
                !wasInstalled -> "Finished installing ${recipe.name}"
                anyExtracted -> "Finished updating ${recipe.name}"
                else -> "${recipe.name} is already up to date"
            }
            onProgress(doneMsg)
            Result.success(targetDir)
        } catch (e: Exception) {
            Timber.e(e, "[VoxDeckJVPA] Install/update failed for %s", recipe.name)
            Result.failure(e)
        }
    }

    /**
     * Downloads the latest `RetroArch.zip` once into the shared cache and
     * cleanly updates `RetroArch/` across every outdated (or all) installed
     * JVPA game directories, preserving user settings (`pilote_son.cfg`, saves,
     * states, BIOS, remaps) and re-patching VoxDeck's speech bridge DLL.
     */
    suspend fun updateRetroArchForAllInstalled(
        context: Context,
        recipes: List<AudiogameRecipe>,
        onlyOutdated: Boolean = true,
        onProgress: (status: String) -> Unit,
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val retroArchUrl = JvpaCatalog.loadRetroArchInfo(context).url
            val conserverPatterns = JvpaCatalog.loadConserverPatterns(context)
            val remoteProbe = runCatching { JvpaUpdateManager.remoteProber(retroArchUrl) }.getOrNull()

            // Collect every installed JVPA game directory that uses RetroArch (including legacy sor1/sor2).
            val candidates = LinkedHashMap<String, Pair<String, File>>()
            for (recipe in recipes) {
                if (!isInstalled(context, recipe)) continue
                val usesRetro = recipe.downloads.any { JvpaUpdateManager.isRetroArchUrl(it) } ||
                    File(gameInstallDir(context, recipe), "RetroArch").isDirectory
                if (usesRetro) {
                    candidates[recipe.id] = recipe.name to gameInstallDir(context, recipe)
                }
            }
            for (legacyDir in JvpaUpdateManager.findLegacyRetroArchDirs(context, recipes)) {
                candidates.putIfAbsent(legacyDir.name, legacyDir.name to legacyDir)
            }

            if (candidates.isEmpty()) {
                return@withContext Result.success(0)
            }

            val targets = if (onlyOutdated && remoteProbe != null) {
                candidates.values.filter { (_, dir) ->
                    val recorded = JvpaUpdateManager.readInstalledVersions(dir)
                    val recordedRetro = recorded[retroArchUrl]
                        ?: recorded.entries.firstOrNull { JvpaUpdateManager.isRetroArchUrl(it.key) }?.value
                    JvpaUpdateManager.isUpdateAvailable(
                        installed = recordedRetro,
                        remote = remoteProbe,
                        fallbackLocalMtimeMs = JvpaUpdateManager.retroArchExeMtime(dir),
                    )
                }
            } else {
                candidates.values.toList()
            }

            if (targets.isEmpty()) {
                return@withContext Result.success(0)
            }

            val sharedCacheDir = JvpaUpdateManager.sharedCacheDir(context)
            val sharedDeltaCacheDir = File(sharedCacheDir, "delta")
            val retroFileName = AudiogameInstaller.filenameForUrl(retroArchUrl, "RetroArch.zip")
            val destArchive = File(sharedCacheDir, retroFileName)

            var cachedFullZip: Pair<File, JvpaArchiveVersion>? = null
            targets.forEachIndexed { idx, (name, dir) ->
                onProgress("Updating RetroArch for $name (${idx + 1} of ${targets.size})")
                val appliedDelta = JvpaDeltaUpdater.tryApplyDeltaUpdate(
                    zipUrl = retroArchUrl,
                    remoteProbe = remoteProbe,
                    targetDir = dir,
                    conserverPatterns = conserverPatterns,
                    sharedDeltaCacheDir = sharedDeltaCacheDir,
                    label = "RetroArch ($name)",
                    onProgress = onProgress,
                )
                if (appliedDelta != null) {
                    AudiogameInstaller.patchBundledSpeechDlls(context, dir)
                    JvpaUpdateManager.recordInstalledVersion(dir, appliedDelta)
                    return@forEachIndexed
                }

                val (archiveFile, downloadedMeta) = cachedFullZip ?: run {
                    onProgress("Downloading RetroArch update")
                    JvpaUpdateManager.ensureArchiveDownloaded(
                        url = retroArchUrl,
                        destFile = destArchive,
                        reuseIfFresh = true,
                        remoteProbe = remoteProbe,
                    ) { pct ->
                        if (pct % 25 == 0) {
                            onProgress("Downloading RetroArch, $pct percent")
                        }
                    }.also { cachedFullZip = it }
                }

                JvpaUpdateManager.extractRetroArchCleanly(archiveFile, dir, conserverPatterns)
                AudiogameInstaller.patchBundledSpeechDlls(context, dir)
                JvpaUpdateManager.recordInstalledVersion(dir, downloadedMeta)
            }

            onProgress("Updated RetroArch for ${targets.size} JVPA game(s)")
            Result.success(targets.size)
        } catch (e: Exception) {
            Timber.e(e, "[VoxDeckJVPA] Failed to update RetroArch across JVPA games")
            Result.failure(e)
        }
    }

    /**
     * One-tap Update All matching desktop `JVPAGames.exe`: updates RetroArch
     * once across all outdated JVPA games, then updates every outdated game
     * package while preserving ROMs, BIOS files, saves, and settings.
     */
    suspend fun updateAllInstalled(
        context: Context,
        recipes: List<AudiogameRecipe>,
        onProgress: (status: String) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            onProgress("Checking installed JVPA games for updates")
            val summary = JvpaUpdateManager.checkForUpdates(context, recipes)
            val outdatedGames = recipes.filter { summary.byGameId[it.id]?.gameUpdateAvailable == true }

            if (summary.retroArchUpdateCount == 0 && outdatedGames.isEmpty()) {
                val msg = "All installed JVPA games and RetroArch are already up to date."
                onProgress(msg)
                return@withContext Result.success(msg)
            }

            var retroUpdated = 0
            if (summary.retroArchUpdateCount > 0) {
                val retroResult = updateRetroArchForAllInstalled(
                    context = context,
                    recipes = recipes,
                    onlyOutdated = true,
                    onProgress = onProgress,
                )
                retroUpdated = retroResult.getOrThrow()
            }

            var gamesUpdated = 0
            outdatedGames.forEachIndexed { idx, recipe ->
                onProgress("Updating ${recipe.name} (${idx + 1} of ${outdatedGames.size})")
                install(
                    context = context,
                    recipe = recipe,
                    forceReinstall = false,
                    onProgress = onProgress,
                ).getOrThrow()
                gamesUpdated++
            }

            val msg = buildString {
                if (retroUpdated > 0) {
                    append("Updated RetroArch for $retroUpdated game${if (retroUpdated == 1) "" else "s"}")
                }
                if (gamesUpdated > 0) {
                    if (isNotEmpty()) append(" and ")
                    append("updated $gamesUpdated JVPA game${if (gamesUpdated == 1) "" else "s"}")
                }
                append('.')
            }
            onProgress(msg)
            Result.success(msg)
        } catch (e: Exception) {
            Timber.e(e, "[VoxDeckJVPA] Batch update all failed")
            Result.failure(e)
        }
    }

    /**
     * Uninstalls a JVPA title: deletes its Wine container, removes its files
     * and download cache, and unregisters its folder from My Library.
     * Mirrors VoxDeckGameUninstaller's uninstallAudiogame for the JVPA root.
     */
    suspend fun uninstall(
        context: Context,
        recipe: AudiogameRecipe,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val candidateDirs = buildList {
                add(gameInstallDir(context, recipe))
                context.getExternalFilesDir(null)?.let { ext ->
                    add(File(ext, "VoxDeck/$COLLECTION_DIR_NAME/${recipe.id}"))
                }
            }

            val manualFolders = PrefManager.customGameManualFolders.toMutableSet()
            var manualChanged = false

            for (dir in candidateDirs) {
                val path = dir.absolutePath
                val appId = runCatching {
                    CustomGameScanner.createLibraryItemFromFolder(path)?.appId
                }.getOrNull()
                if (appId != null) {
                    withContext(Dispatchers.Main) {
                        ContainerUtils.deleteContainer(context, appId)
                    }
                }
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
                if (manualFolders.remove(path)) {
                    manualChanged = true
                }
            }

            File(context.cacheDir, "$CACHE_DIR_NAME/${recipe.id}").deleteRecursively()

            if (manualChanged) {
                PrefManager.customGameManualFolders = manualFolders
            }
            CustomGameScanner.invalidateCache()
            Result.success("Uninstalled ${recipe.name}")
        } catch (e: Exception) {
            Timber.e(e, "[VoxDeckJVPA] Failed to uninstall %s", recipe.name)
            Result.failure(e)
        }
    }
}

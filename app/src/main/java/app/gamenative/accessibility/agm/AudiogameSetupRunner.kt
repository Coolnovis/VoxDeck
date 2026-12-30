package app.gamenative.accessibility.agm

import android.content.Context
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import java.io.File
import timber.log.Timber

/**
 * Makes Audiogame Manager games that ship as a Windows installer playable without seeing the
 * installer. Called just before such a game launches:
 *
 *  - If the game is already installed (the recipe's launcherExe exists in the Wine prefix, or
 *    the same file name exists in the game folder), the container is pointed at the game and
 *    the installer's arguments are cleared.
 *  - Otherwise the container runs the staged installer with silent switches, so it installs
 *    without a wizard nobody can see. If that silent run did not install the game, the next
 *    launch opens the installer normally so Wine Access can read its setup wizard.
 *
 * Containers whose executable the user has pointed somewhere other than the installer are left
 * alone.
 */
object AudiogameSetupRunner {

    /** Arguments for Inno Setup: no wizard, no message boxes, no restart prompt, no "this will install" question. */
    private const val INNO_SILENT_ARGS = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-"
    private const val NSIS_SILENT_ARGS = "/S"

    /** How much of an installer to scan for its toolkit's name. Both names sit near the start. */
    private const val SIGNATURE_SCAN_BYTES = 4 * 1024 * 1024

    /** Container extra marking a launch that runs a silent installer until its process ends. */
    private const val EXTRA_SILENT_INSTALL_SESSION = "silentInstallSession"

    fun isSilentInstallSession(container: Container): Boolean =
        container.getExtra(EXTRA_SILENT_INSTALL_SESSION, "").trim().equals("true", ignoreCase = true)

    private fun updateSilentInstallSession(container: Container, active: Boolean): Boolean {
        if (isSilentInstallSession(container) == active) return false
        container.putExtra(EXTRA_SILENT_INSTALL_SESSION, if (active) "true" else null)
        return true
    }

    private fun clearSilentInstallSessionData(container: Container) {
        if (updateSilentInstallSession(container, false)) container.saveData()
    }

    /**
     * Updates [container] for this launch and returns a sentence to announce, or null when the
     * game isn't an installer-based Audiogame Manager game or nothing needed changing.
     */
    fun prepareLaunch(context: Context, container: Container): String? = try {
        prepare(context, container)
    } catch (e: Exception) {
        Timber.w(e, "[VoxDeckAGM] Could not prepare installer launch for %s", container.id)
        null
    }

    private fun prepare(context: Context, container: Container): String? {
        val gameDir = ContainerUtils.getADrivePath(container.drives)?.let(::File) ?: run {
            clearSilentInstallSessionData(container)
            return null
        }
        if (!gameDir.isDirectory || !AudiogameInstaller.isAudiogameFolder(context, gameDir.absolutePath)) {
            clearSilentInstallSessionData(container)
            return null
        }
        val recipe = AudiogameCatalog.load(context).firstOrNull { it.id == gameDir.name } ?: run {
            clearSilentInstallSessionData(container)
            return null
        }
        if (recipe.installType != "installer_exe") {
            clearSilentInstallSessionData(container)
            return null
        }

        // Null when the "installer" was already unpacked at install time (the 7z
        // recipes): then there is nothing to run, only a game to point at.
        val installer = recipe.downloads
            .mapIndexed { idx, url -> AudiogameInstaller.filenameForUrl(url, "${recipe.id}_$idx.bin") }
            .filter { it.endsWith(".exe", ignoreCase = true) }
            .map { File(gameDir, it) }
            .firstOrNull { it.isFile }

        val current = container.executablePath.replace('/', '\\').trim().removePrefix("A:\\").removePrefix("a:\\")
        val pointsAtInstaller = installer != null &&
            (current.isEmpty() || current.equals(installer.name, ignoreCase = true))
        val pointsAtGame = current.endsWith("\\" + recipe.launcherExe.replace('/', '\\').substringAfterLast('\\'), ignoreCase = true) ||
            current.equals(recipe.launcherExe.replace('/', '\\').substringAfterLast('\\'), ignoreCase = true)
        if (installer == null) {
            // Unpacked at install time: retarget only a container that is unset or
            // already points at the game; leave a user's own choice alone.
            if (current.isNotEmpty() && !pointsAtGame) {
                clearSilentInstallSessionData(container)
                return null
            }
        } else if (!pointsAtInstaller && !pointsAtGame) {
            clearSilentInstallSessionData(container)
            return null
        }

        val silentMarker = silentAttemptMarker(gameDir)
        val installed = findInstalledGame(container, gameDir, recipe, installer)
        if (installed != null) {
            runCatching { silentMarker.delete() }
            runCatching { AudiogameInstaller.updateLauncherHintAfterInstall(gameDir, recipe, installed.hostFile) }
            // The installer put the game outside the game folder, where its bundled
            // nvdaControllerClient/Tolk DLLs were never swapped for VoxDeck's speech bridge, and
            // a DLL beside the game wins over the bridge in system32. Swap them in its own folder.
            installed.hostFile.parentFile?.let { AudiogameInstaller.patchBundledSpeechDlls(context, it) }
            val sessionChanged = updateSilentInstallSession(container, false)
            if (container.executablePath != installed.exePath || container.execArgs.isNotEmpty() || sessionChanged) {
                container.executablePath = installed.exePath
                container.execArgs = ""
                container.saveData()
                Timber.i("[VoxDeckAGM] %s is installed; launching %s", recipe.id, installed.exePath)
                return "${recipe.name} is installed. Starting the game."
            }
            return null
        }

        val inst = installer ?: run {
            clearSilentInstallSessionData(container)
            return null
        }
        val args = silentArgsFor(recipe, inst) ?: run {
            clearSilentInstallSessionData(container)
            Timber.i("[VoxDeckAGM] No known silent switches for %s; running its installer normally", recipe.id)
            return null
        }
        // A previous launch already tried these silent switches and the game is still not
        // installed. Do not retry the failing silent run forever: open the installer normally,
        // so its setup wizard can be read with Wine Access and completed by the player.
        if (shouldFallbackToInteractiveInstall(args, container.execArgs, silentMarker.isFile)) {
            runCatching { silentMarker.writeText("interactive\n") }
            updateSilentInstallSession(container, false)
            container.executablePath = inst.name
            container.execArgs = ""
            container.saveData()
            Timber.i("[VoxDeckAGM] Silent install of %s did not finish; opening its installer normally", recipe.id)
            return "Opening the setup for ${recipe.name}. Complete the setup window, then play " +
                "${recipe.name} again to start the game."
        }
        runCatching { silentMarker.writeText("silent\n") }
        updateSilentInstallSession(container, true)
        container.executablePath = inst.name
        container.execArgs = args
        container.saveData()
        Timber.i("[VoxDeckAGM] Running %s silently with %s", inst.name, args)
        return "Installing ${recipe.name} without its setup window. This can take a few minutes, " +
            "and the screen stays on launching while it works. When it has finished, exit, " +
            "then play ${recipe.name} again to start the game."
    }

    /**
     * The installed game's executable as VoxDeck stores it: an absolute C: path inside the Wine
     * prefix, or a path relative to the game folder (A:). Null when it isn't installed yet.
     */
    private class InstalledGame(val exePath: String, val hostFile: File)

    private fun findInstalledGame(container: Container, gameDir: File, recipe: AudiogameRecipe, installer: File?): InstalledGame? {
        val launcher = recipe.launcherExe.trim().replace('/', '\\')
        if (!launcher.endsWith(".exe", ignoreCase = true)) return null

        // Search the prefix, not only the recipe's exact path: installers choose Program Files
        // or Program Files (x86) and their own folder spelling. Match the launcher name
        // case-insensitively anywhere under drive_c, preferring the usual install roots and a
        // folder that resembles the recipe's folder.
        val driveC = File(container.rootDir, ".wine/drive_c")
        val launcherDir = launcher.substringBeforeLast('\\', "").substringAfterLast('\\')
        val found = findInstalledLauncher(driveC, launcher, listOf(launcherDir, recipe.name, recipe.id), installer)
        if (found != null) {
            // Use the names as they are on disk, so the launcher can also find the game's folder.
            val onDisk = runCatching { driveC.canonicalFile.toPath().relativize(found.canonicalFile.toPath()) }.getOrNull()
            if (onDisk != null) return InstalledGame("C:\\" + onDisk.joinToString("\\"), found)
        }

        // Anywhere in the game folder, for installs pointed at A: with /DIR or similar.
        val exeName = launcher.substringAfterLast('\\')
        val installerCanonical = installer?.let { runCatching { it.canonicalFile }.getOrNull() }
        val rootPath = gameDir.canonicalFile.toPath()
        return gameDir.walkTopDown().maxDepth(5)
            .firstOrNull { it.isFile && it.name.equals(exeName, ignoreCase = true) && !isSameFile(it, installerCanonical) }
            ?.let { InstalledGame(rootPath.relativize(it.canonicalFile.toPath()).toString().replace('/', '\\'), it) }
    }

    /**
     * Finds an installed launcher under [driveC]. Checks the recipe's exact C: path first, then
     * the same executable file name in Program Files, Program Files (x86) and the rest of the
     * prefix (case-insensitive, as Windows paths are). [hints] are folder/game names used only
     * to rank candidates when several files share the launcher name; [installer] is never
     * returned. This does not depend on any particular game or recipe.
     */
    internal fun findInstalledLauncher(
        driveC: File,
        launcherExe: String,
        hints: List<String> = emptyList(),
        installer: File? = null,
    ): File? {
        if (!driveC.isDirectory) return null
        val launcher = launcherExe.trim().replace('/', '\\')
        if (!launcher.endsWith(".exe", ignoreCase = true)) return null
        val installerCanonical = installer?.let { runCatching { it.canonicalFile }.getOrNull() }

        if (launcher.length > 3 && launcher[1] == ':' && launcher[0].equals('c', ignoreCase = true)) {
            val segments = launcher.substring(3).split('\\').filter { it.isNotEmpty() }
            val exact = resolveIgnoringCase(driveC, segments)
            if (exact?.isFile == true && !isSameFile(exact, installerCanonical)) return exact
        }

        val exeName = launcher.substringAfterLast('\\')
        if (exeName.isEmpty()) return null

        val skipDirs = setOf(
            "windows", "users", "programdata", "voxdeck", "dosdevices",
            "\$recycle.bin", "system volume information",
        )
        val topDirs = driveC.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: return null
        val programFiles = topDirs.filter {
            it.name.equals("Program Files", ignoreCase = true) || it.name.equals("Program Files (x86)", ignoreCase = true)
        }
        val otherDirs = topDirs.filter { it !in programFiles && it.name.lowercase() !in skipDirs }
        val recipeDirNorm = normalizeMatchName(launcher.substringBeforeLast('\\', "").substringAfterLast('\\'))
        val hintNorms = hints.map(::normalizeMatchName).filter { it.isNotEmpty() }

        var best: File? = null
        var bestScore = Int.MAX_VALUE
        for (root in programFiles + otherDirs) {
            val inProgramFiles = root in programFiles
            val candidates = findFilesNamed(root, exeName, installerCanonical, if (inProgramFiles) 6 else 4)
            for (candidate in candidates) {
                var score = if (inProgramFiles) 0 else 100
                val parentNorm = normalizeMatchName(candidate.parentFile?.name.orEmpty())
                if (recipeDirNorm.isNotEmpty()) {
                    if (parentNorm == recipeDirNorm) score -= 30
                    else if (parentNorm.isNotEmpty() && (parentNorm.contains(recipeDirNorm) || recipeDirNorm.contains(parentNorm))) score -= 15
                }
                if (hintNorms.any { it == parentNorm || (parentNorm.isNotEmpty() && (parentNorm.contains(it) || it.contains(parentNorm))) }) {
                    score -= 10
                }
                score += candidate.relativeTo(driveC).path.count { it == File.separatorChar }
                val candidateKey = candidate.absolutePath.lowercase()
                if (score < bestScore || (score == bestScore && candidateKey < (best?.absolutePath?.lowercase() ?: ""))) {
                    best = candidate
                    bestScore = score
                }
            }
        }
        return best
    }

    private fun normalizeMatchName(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]"), "")

    private fun findFilesNamed(root: File, exeName: String, installerCanonical: File?, maxDepth: Int): List<File> {
        val results = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles() ?: return
            for (child in children.sortedBy { it.name.lowercase() }) {
                if (child.isDirectory) {
                    val symlink = runCatching { java.nio.file.Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                    if (!symlink) walk(child, depth + 1)
                } else if (child.isFile && child.name.equals(exeName, ignoreCase = true) && !isSameFile(child, installerCanonical)) {
                    results.add(child)
                }
            }
        }
        walk(root, 0)
        return results
    }

    private fun isSameFile(file: File, canonicalOther: File?): Boolean {
        if (canonicalOther == null) return false
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return canonical == canonicalOther
    }

    /** Follows [segments] below [base], matching each name without regard to case, as Windows does. */
    private fun resolveIgnoringCase(base: File, segments: List<String>): File? {
        var dir = base
        for (segment in segments) {
            val exact = File(dir, segment)
            dir = if (exact.exists()) {
                exact
            } else {
                dir.listFiles()?.firstOrNull { it.name.equals(segment, ignoreCase = true) } ?: return null
            }
        }
        return dir
    }

    /** Marker in the game folder: a silent attempt happened, or its wizard was already opened. */
    internal fun silentAttemptMarker(gameDir: File): File = File(gameDir, ".voxdeck-silent-attempted")

    /**
     * True when a silent install was already tried for this game and the game is still not
     * installed. The next launch then runs the installer interactively instead of retrying the
     * silent switches. Containers saved by the old runner already carry the silent arguments
     * without a marker, so a matching [currentExecArgs] also counts as a failed silent attempt.
     */
    internal fun shouldFallbackToInteractiveInstall(
        silentArgs: String,
        currentExecArgs: String,
        markerExists: Boolean,
    ): Boolean {
        if (silentArgs.isBlank()) return false
        return markerExists || currentExecArgs.trim() == silentArgs.trim()
    }

    /**
     * Silent switches for the installer. Inno Setup's "/silent" still shows a progress window and
     * can stop on a message box, so Inno installers get the fully silent set instead.
     */
    internal fun silentArgsFor(recipe: AudiogameRecipe, installer: File): String? {
        val recipeArgs = recipe.silentArgs.trim()
        val kind = detectInstallerKind(installer)
        val lower = recipeArgs.lowercase()
        return when {
            kind == InstallerKind.INNO -> INNO_SILENT_ARGS
            recipeArgs.isNotEmpty() && (lower == "/silent" || lower == "/verysilent") -> INNO_SILENT_ARGS
            recipeArgs.isNotEmpty() -> recipeArgs
            kind == InstallerKind.NSIS -> NSIS_SILENT_ARGS
            else -> null
        }
    }

    internal enum class InstallerKind { INNO, NSIS, UNKNOWN }

    internal fun detectInstallerKind(installer: File): InstallerKind {
        val bytes = try {
            installer.inputStream().use { input ->
                val buf = ByteArray(minOf(SIGNATURE_SCAN_BYTES.toLong(), installer.length()).toInt())
                var read = 0
                while (read < buf.size) {
                    val n = input.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                buf.copyOf(read)
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckAGM] Could not read %s", installer.absolutePath)
            return InstallerKind.UNKNOWN
        }
        // Latin-1 maps every byte to one char, so ASCII markers can be found with a plain search.
        val text = String(bytes, Charsets.ISO_8859_1)
        return when {
            text.contains("Inno Setup") -> InstallerKind.INNO
            text.contains("Nullsoft") -> InstallerKind.NSIS
            else -> InstallerKind.UNKNOWN
        }
    }
}

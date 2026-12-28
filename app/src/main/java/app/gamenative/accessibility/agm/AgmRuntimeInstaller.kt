package app.gamenative.accessibility.agm

import android.content.Context
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import com.winlator.xenvironment.ImageFs
import com.winlator.xenvironment.components.GuestProgramLauncherComponent
import java.io.File
import java.io.RandomAccessFile
import timber.log.Timber

/**
 * Applies Audiogame Manager recipe runtimes (winetricks verbs) to the
 * shared Wine prefix at first launch.
 *
 * Why first launch and not install time: running a Windows installer needs
 * a guest executor, and the only one VoxDeck has is the launch
 * environment's [GuestProgramLauncherComponent] — the same mechanism
 * WineMono uses to install the Mono MSI before a game starts. The AGM
 * installer runs in a foreground service with no Wine session, so it
 * cannot do this work; what it can do (and now does) is tell the player
 * the runtimes will be set up on first play.
 *
 * The pass runs inside the launcher's pre-unpack hook, after Wine Mono is
 * settled and before the game starts. It is a no-op for non-AGM games and
 * for AGM games whose runtimes already probe as present, so a normal
 * launch pays only a few file checks. Failures are announced and the game
 * launches anyway — a runtime that would not install must never wedge the
 * library — and nothing is recorded as installed unless [AgmWinetricks]'s
 * probe agrees afterwards.
 */
object AgmRuntimeInstaller {

    private const val SEVENZZ_LIB_NAME = "libvoxdeck7zz.so"
    private const val UNSUPPORTED_MARKER = ".voxdeck-unsupported-announced"

    fun ensureForLaunch(
        context: Context,
        container: Container,
        imageFs: ImageFs,
        launcher: GuestProgramLauncherComponent,
    ) {
        try {
            run(context, container, imageFs, launcher)
        } catch (e: Exception) {
            Timber.e(e, "[VoxDeckAGM] Runtime setup failed unexpectedly; launching without it")
        }
    }

    private fun run(
        context: Context,
        container: Container,
        imageFs: ImageFs,
        launcher: GuestProgramLauncherComponent,
    ) {
        val gameDir = ContainerUtils.getADrivePath(container.drives)?.let(::File) ?: return
        if (!gameDir.isDirectory) return
        if (!AudiogameInstaller.isAudiogameFolder(context, gameDir.absolutePath)) return
        val recipe = AudiogameCatalog.load(context).firstOrNull { it.id == gameDir.name } ?: return
        val plan = AgmWinetricks.plan(recipe)
        if (plan.isEmpty) return

        val prefixDir = File(imageFs.wineprefix)
        // No prefix yet (first-ever boot is still creating it): the setup
        // pass on the NEXT launch will find system.reg and do the work.
        if (!File(prefixDir, "system.reg").isFile) return

        var stamp = AgmWinetricks.Stamp.read(prefixDir)
        val pending = plan.toApply.filterNot { AgmWinetricks.isApplied(it, prefixDir, stamp) }

        if (plan.unsupported.isNotEmpty()) {
            val marker = File(gameDir, UNSUPPORTED_MARKER)
            if (!marker.isFile) {
                announce(
                    "${recipe.name} also needs " +
                        plan.unsupported.joinToString(", ") { it.second } +
                        ", which VoxDeck cannot install yet.",
                )
                runCatching { marker.writeText(plan.unsupported.joinToString(",") { it.first }) }
            }
        }
        if (pending.isEmpty()) return

        val bytes = plan.downloadBytes(pending)
        val sizeNote = if (bytes >= 20_000_000L) {
            " The one-time downloads come to about ${bytes / 1_000_000} megabytes."
        } else {
            ""
        }
        announce(
            "Setting up Windows runtimes for ${recipe.name}: " +
                pending.joinToString(", ") { it.displayName } + "." + sizeNote +
                " This can take several minutes; the game starts when setup finishes.",
        )

        val session = Session(context, prefixDir, launcher)
        var failures = 0
        try {
            for (verb in pending) {
                announce("Installing ${verb.displayName} for ${recipe.name}.")
                when (val outcome = session.runVerb(verb)) {
                    is Outcome.Failed -> {
                        failures++
                        announce("Could not install ${verb.displayName}: ${outcome.reason}. ${recipe.name} may not run properly without it.")
                    }
                    is Outcome.Ran -> {
                        val updated = stamp.withEntry(
                            verb.name,
                            AgmWinetricks.StampEntry(System.currentTimeMillis(), outcome.placedFiles),
                        )
                        if (AgmWinetricks.isApplied(verb, prefixDir, updated)) {
                            stamp = updated
                            stamp.write(prefixDir)
                            Timber.i("[VoxDeckAGM] Runtime applied: %s", verb.name)
                        } else {
                            failures++
                            announce("Could not install ${verb.displayName}: it did not take effect in the prefix. ${recipe.name} may not run properly without it.")
                            Timber.w("[VoxDeckAGM] Probe still failing after running verb %s", verb.name)
                        }
                    }
                }
            }
        } finally {
            session.cleanup()
        }
        if (failures == 0) {
            announce("Windows runtimes for ${recipe.name} are ready.")
        } else {
            announce("Runtime setup for ${recipe.name} finished with problems. Starting the game anyway.")
        }
    }

    private fun announce(text: String) {
        Timber.i("[VoxDeckAGM] %s", text)
        VoxDeckSpeechRouter.announce(text)
    }

    private sealed interface Outcome {
        data class Ran(val placedFiles: Map<String, String>) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    private class VerbException(reason: String) : Exception(reason)

    private class Session(
        private val context: Context,
        private val prefixDir: File,
        private val launcher: GuestProgramLauncherComponent,
    ) {
        private val cacheDir = File(context.filesDir, "VoxDeck/winetricks-cache").apply { mkdirs() }
        private val scratchDir = File(context.cacheDir, "voxdeck-winetricks").apply { mkdirs() }
        private val stagingDir = File(prefixDir, AgmWinetricks.STAGING_DIR)
        private val pendingRegWrites = mutableListOf<AgmWinetricks.RegWrite>()
        private var placedFiles = LinkedHashMap<String, String>()

        fun runVerb(verb: AgmWinetricks.Verb): Outcome {
            placedFiles = LinkedHashMap()
            pendingRegWrites.clear()
            return try {
                for (step in verb.steps) {
                    execute(step)
                }
                flushRegistry()
                Outcome.Ran(placedFiles)
            } catch (e: VerbException) {
                Outcome.Failed(e.message ?: "failed")
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckAGM] Verb %s failed", verb.name)
                Outcome.Failed(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
            }
        }

        fun cleanup() {
            runCatching { stagingDir.deleteRecursively() }
            runCatching { scratchDir.deleteRecursively() }
        }

        private fun execute(step: AgmWinetricks.Step) {
            when (step) {
                is AgmWinetricks.Step.Fetch -> ensureCached(step.download)
                is AgmWinetricks.Step.Extract -> extract(step)
                is AgmWinetricks.Step.ExtractFromArchives -> extractFromArchives(step)
                is AgmWinetricks.Step.PlaceFile -> placeFile(step)
                is AgmWinetricks.Step.PlaceFiles -> placeFiles(step)
                is AgmWinetricks.Step.StageForGuest -> stageForGuest(step)
                is AgmWinetricks.Step.Guest -> guest(step)
                is AgmWinetricks.Step.Regsvr -> regsvr(step.dll, step.bitness)
                is AgmWinetricks.Step.RegsvrPlaced -> {
                    flushRegistry()
                    val dir = File(prefixDir, AgmWinetricks.SYSWOW64)
                    dir.listFiles()
                        ?.filter { it.isFile && AgmWinetricks.nameMatchesGlob(it.name, step.glob) }
                        ?.sortedBy { it.name }
                        ?.forEach { regsvr(it.name, 32) }
                }
                is AgmWinetricks.Step.Reg -> pendingRegWrites += step.write
                is AgmWinetricks.Step.SetWinver -> {
                    flushRegistry()
                    Timber.i("[VoxDeckAGM] winecfg -v %s: %s", step.version, exec("wine winecfg -v ${step.version}").takeLast(200))
                    exec("wineserver -w")
                }
                AgmWinetricks.Step.RemoveMono -> removeMono()
                is AgmWinetricks.Step.CopyInPrefix -> copyInPrefix(step)
                is AgmWinetricks.Step.TouchPrefixFile -> {
                    val file = File(prefixDir, step.path)
                    file.parentFile?.mkdirs()
                    if (!file.isFile) file.writeText("")
                }
            }
        }

        // --------------------------------------------------------------
        // Downloads: cached by payload, hash-verified before every use.
        // --------------------------------------------------------------

        private fun ensureCached(download: AgmWinetricks.Download): File {
            val dir = File(cacheDir, download.cacheKey).apply { mkdirs() }
            val dest = File(dir, download.fileName)
            if (dest.isFile && AgmWinetricks.sha256Hex(dest) == download.sha256) return dest
            for (url in download.urls) {
                try {
                    AudiogameInstaller.downloadWithFallback(url, dest) { }
                } catch (e: Exception) {
                    Timber.w(e, "[VoxDeckAGM] Runtime download failed from %s", url)
                    continue
                }
                if (dest.isFile && AgmWinetricks.sha256Hex(dest) == download.sha256) return dest
                Timber.w("[VoxDeckAGM] Runtime download from %s failed its checksum", url)
                dest.delete()
            }
            throw VerbException("the download failed — check the network connection")
        }

        private fun resolveSource(source: AgmWinetricks.Source): File = when (source) {
            is AgmWinetricks.Source.Downloaded -> ensureCached(source.download)
            is AgmWinetricks.Source.Scratch -> File(scratchDir, source.path)
            is AgmWinetricks.Source.Prefix -> File(prefixDir, source.path)
        }

        // --------------------------------------------------------------
        // Extraction through the bundled 7zz, as the AGM installer does.
        // --------------------------------------------------------------

        private fun sevenZz(): File {
            val tool = File(context.applicationInfo.nativeLibraryDir, SEVENZZ_LIB_NAME)
            if (!tool.isFile) throw VerbException("the bundled extraction tool is missing from this build")
            return tool
        }

        private fun extract(step: AgmWinetricks.Step.Extract) {
            var source = resolveSource(step.from)
            if (!source.isFile) throw VerbException("a needed package file is missing")
            if (step.carveCab) {
                source = carveCabinet(source)
            }
            val outDir = File(scratchDir, step.into).apply { mkdirs() }
            AudiogameInstaller.runSevenZz(
                listOf(sevenZz().path, "x", "-y", "-aoa", "-o" + outDir.path, "--", source.path, step.pattern),
                okExitCodes = setOf(0, 1),
            )
            if (outDir.walkTopDown().none { it.isFile }) {
                throw VerbException("extraction produced nothing")
            }
        }

        private fun extractFromArchives(step: AgmWinetricks.Step.ExtractFromArchives) {
            val fromDir = File(scratchDir, step.fromDir)
            val archives = fromDir.listFiles()
                ?.filter { it.isFile && AgmWinetricks.nameMatchesGlob(it.name, step.archiveGlob) }
                .orEmpty()
            if (archives.isEmpty()) throw VerbException("the DirectX packages were not found")
            val outDir = File(scratchDir, step.into).apply { mkdirs() }
            var produced = 0
            for (archive in archives) {
                val stage = File(scratchDir, step.into + "-tmp-" + archive.nameWithoutExtension).apply { mkdirs() }
                AudiogameInstaller.runSevenZz(
                    listOf(sevenZz().path, "x", "-y", "-aoa", "-o" + stage.path, "--", archive.path, "*"),
                    okExitCodes = setOf(0, 1),
                )
                stage.walkTopDown().filter { it.isFile }.forEach { file ->
                    if (step.entryGlobs.any { AgmWinetricks.nameMatchesGlob(file.name, it) }) {
                        file.copyTo(File(outDir, file.name), overwrite = true)
                        produced++
                    }
                }
                stage.deleteRecursively()
            }
            if (produced == 0) throw VerbException("the DirectX packages contained none of the needed files")
        }

        /**
         * Carves the embedded cabinet out of a self-extracting package (the
         * Windows 7 SP1 installers): finds the largest MSCF cabinet whose
         * declared length fits the file — the scan cabextract performs —
         * and writes it to scratch as a plain .cab for 7zz.
         */
        private fun carveCabinet(source: File): File {
            val out = File(scratchDir, "carved-" + source.name + ".cab")
            if (out.isFile && out.length() > 0) return out
            RandomAccessFile(source, "r").use { raf ->
                val size = raf.length()
                val chunk = ByteArray(1024 * 1024)
                var bestOffset = -1L
                var bestLength = 0L
                var fileOffset = 0L
                var carry = ByteArray(0)
                while (fileOffset < size) {
                    val read = raf.read(chunk)
                    if (read <= 0) break
                    val window = carry + chunk.copyOf(read)
                    var i = 0
                    while (i + 4 <= window.size) {
                        if (window[i] == 'M'.code.toByte() && window[i + 1] == 'S'.code.toByte() &&
                            window[i + 2] == 'C'.code.toByte() && window[i + 3] == 'F'.code.toByte()
                        ) {
                            val absolute = fileOffset - carry.size + i
                            if (absolute + 16 <= size) {
                                raf.seek(absolute + 8)
                                val length = raf.readUnsignedByte() or
                                    (raf.readUnsignedByte() shl 8) or
                                    (raf.readUnsignedByte() shl 16) or
                                    (raf.readUnsignedByte() shl 24)
                                val lengthLong = length.toLong() and 0xFFFFFFFFL
                                if (lengthLong > 0 && absolute + lengthLong <= size && lengthLong > bestLength) {
                                    bestOffset = absolute
                                    bestLength = lengthLong
                                }
                                raf.seek(fileOffset + read)
                            }
                        }
                        i++
                    }
                    // Only the last 3 bytes can hold a magic split across
                    // the chunk boundary; carry them into the next window.
                    carry = window.takeLast(3).toByteArray()
                    fileOffset += read
                }
                if (bestOffset < 0) throw VerbException("no cabinet found inside ${source.name}")
                raf.seek(bestOffset)
                out.outputStream().use { output ->
                    var remaining = bestLength
                    val buffer = ByteArray(1024 * 1024)
                    while (remaining > 0) {
                        val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        remaining -= n
                    }
                }
            }
            return out
        }

        // --------------------------------------------------------------
        // File placement into the prefix.
        // --------------------------------------------------------------

        private fun findInStage(stage: String, fileName: String): File? {
            val dir = File(scratchDir, stage)
            if (!dir.isDirectory) return null
            return dir.walkTopDown().firstOrNull { it.isFile && it.name.equals(fileName, ignoreCase = true) }
        }

        private fun placeFile(step: AgmWinetricks.Step.PlaceFile) {
            val found = findInStage(step.stage, step.fileName)
                ?: throw VerbException("the package did not contain ${step.fileName}")
            val dest = File(prefixDir, step.dest)
            dest.parentFile?.mkdirs()
            found.copyTo(dest, overwrite = true)
            placedFiles[step.dest] = AgmWinetricks.sha256Hex(dest)
        }

        private fun placeFiles(step: AgmWinetricks.Step.PlaceFiles) {
            val dir = File(scratchDir, step.stage)
            val matches = if (dir.isDirectory) {
                dir.walkTopDown().filter { it.isFile && AgmWinetricks.nameMatchesGlob(it.name, step.glob) }.toList()
            } else {
                emptyList()
            }
            if (matches.isEmpty()) throw VerbException("the package did not contain ${step.glob} files")
            val destDir = File(prefixDir, step.destDir).apply { mkdirs() }
            for (file in matches) {
                val name = if (step.lowercaseNames) file.name.lowercase() else file.name
                val dest = File(destDir, name)
                file.copyTo(dest, overwrite = true)
                placedFiles[step.destDir + "/" + name] = AgmWinetricks.sha256Hex(dest)
            }
        }

        private fun copyInPrefix(step: AgmWinetricks.Step.CopyInPrefix) {
            flushRegistry()
            val source = step.fromCandidates.map { File(prefixDir, it) }.firstOrNull { it.isFile }
                ?: throw VerbException("the installer did not leave the expected file behind")
            val dest = File(prefixDir, step.to)
            dest.parentFile?.mkdirs()
            source.copyTo(dest, overwrite = true)
            placedFiles[step.to] = AgmWinetricks.sha256Hex(dest)
        }

        // --------------------------------------------------------------
        // Guest execution.
        // --------------------------------------------------------------

        private fun exec(command: String): String =
            try {
                launcher.execShellCommand(command)
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckAGM] Guest command failed: %s", command)
                ""
            }

        private fun guest(step: AgmWinetricks.Step.Guest) {
            flushRegistry()
            val command = if (step.envPrefix != null) "${step.envPrefix} ${step.command}" else step.command
            val output = exec(command)
            Timber.i("[VoxDeckAGM] Guest step %s -> %s", step.command, output.takeLast(300))
            if (step.wineserverWait) exec("wineserver -w")
        }

        private fun regsvr(dll: String, bitness: Int) {
            flushRegistry()
            val exe = if (bitness == 32) {
                "C:\\\\windows\\\\syswow64\\\\regsvr32.exe"
            } else {
                "C:\\\\windows\\\\system32\\\\regsvr32.exe"
            }
            val output = exec("wine $exe /s $dll")
            Timber.i("[VoxDeckAGM] regsvr32 %s (%d-bit) -> %s", dll, bitness, output.takeLast(200))
        }

        private fun stageForGuest(step: AgmWinetricks.Step.StageForGuest) {
            val source = when (val from = step.from) {
                is AgmWinetricks.Source.Downloaded -> ensureCached(from.download)
                is AgmWinetricks.Source.Scratch -> findInStage(from.path, step.fileName)
                    ?: throw VerbException("the package did not contain ${step.fileName}")
                is AgmWinetricks.Source.Prefix -> File(prefixDir, from.path)
            }
            if (!source.isFile) throw VerbException("a needed package file is missing")
            stagingDir.mkdirs()
            source.copyTo(File(stagingDir, step.asName), overwrite = true)
        }

        /**
         * Registry steps accumulate and are imported in one regedit pass,
         * flushed before anything that must observe them and at verb end.
         * The trailing wineserver wait makes the on-disk registry files
         * current again, which is what the probes read.
         */
        private fun flushRegistry() {
            if (pendingRegWrites.isEmpty()) return
            val writes = pendingRegWrites.toList()
            pendingRegWrites.clear()
            stagingDir.mkdirs()
            val regFile = File(stagingDir, "voxdeck-reg.reg")
            regFile.writeText(AgmWinetricks.renderRegFile(writes))
            val output = exec("wine regedit /s C:\\\\voxdeck-runtimes\\\\voxdeck-reg.reg")
            Timber.i("[VoxDeckAGM] Imported %d registry writes -> %s", writes.size, output.takeLast(200))
            exec("wineserver -w")
        }

        /** winetricks' remove_mono, step for step. */
        private fun removeMono() {
            flushRegistry()
            val list = exec("WINEDEBUG=-all wine uninstaller --list")
            var removedAny = false
            for (line in list.lineSequence()) {
                if (!line.contains("Wine Mono")) continue
                val uuid = line.substringBefore('|').trim()
                if (uuid.isEmpty()) continue
                exec("wine uninstaller --remove $uuid")
                removedAny = true
            }
            if (!removedAny) return
            exec("wineserver -w")
            pendingRegWrites += AgmWinetricks.RegWrite(
                "HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v3.5", null, deleteKey = true,
            )
            pendingRegWrites += AgmWinetricks.RegWrite(
                "HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v4", null, deleteKey = true,
            )
            flushRegistry()
            for (dir in listOf(AgmWinetricks.SYSWOW64, AgmWinetricks.SYSTEM32)) {
                val mscoree = File(prefixDir, "$dir/mscoree.dll")
                if (mscoree.isFile && fileContainsAscii(mscoree, "WINE_MONO_OVERRIDES")) {
                    runCatching { mscoree.delete() }
                }
            }
        }

        private fun fileContainsAscii(file: File, needle: String): Boolean {
            val target = needle.toByteArray(Charsets.US_ASCII)
            val bytes = try {
                file.readBytes()
            } catch (e: Exception) {
                return false
            }
            if (target.isEmpty() || bytes.size < target.size) return false
            for (i in 0..bytes.size - target.size) {
                var match = true
                for (j in target.indices) {
                    if (bytes[i + j] != target[j]) {
                        match = false
                        break
                    }
                }
                if (match) return true
            }
            return false
        }
    }
}

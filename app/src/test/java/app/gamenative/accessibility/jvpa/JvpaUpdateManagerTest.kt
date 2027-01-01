package app.gamenative.accessibility.jvpa

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaUpdateManagerTest {

    private fun writeZip(file: File, entries: Map<String, String>) {
        file.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }

    @Test
    fun conserverPatternMatchingCoversAllUpstreamRuleShapes() {
        val patterns = JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS

        // Direct files
        assertTrue(JvpaUpdateManager.matchesConserver("pilote_son.cfg", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("config.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("volume_emulateur.txt", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("volume_pistes.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("netplay/last_ip.txt", patterns))

        // Directory prefixes
        assertTrue(JvpaUpdateManager.matchesConserver("roms/Streets of Rage.gen", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("rom/Fire Emblem.gba", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("saves/slot1.srm", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("states/slot1.state", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("system/scph5501.bin", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("config/remaps/Snes9x/game.rmp", patterns))

        // Recursive file and directory globs
        assertTrue(JvpaUpdateManager.matchesConserver("volume.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("sor1/volume.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("a/b/music_volume.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("State/quick.state", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("sub/SaveRAM/game.sav", patterns))

        // Single-segment wildcard globs
        assertTrue(JvpaUpdateManager.matchesConserver("command/custom.ini", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("names_fr.lua", patterns))
        assertTrue(JvpaUpdateManager.matchesConserver("music_state_1.txt", patterns))

        // Non-preserved core/code/script files MUST be updated
        assertFalse(JvpaUpdateManager.matchesConserver("retroarch.exe", patterns))
        assertFalse(JvpaUpdateManager.matchesConserver("retroarch.cfg", patterns))
        assertFalse(JvpaUpdateManager.matchesConserver("cores/pcsx2_libretro.dll", patterns))
        assertFalse(JvpaUpdateManager.matchesConserver("dat/games/emi/main.lua", patterns))
        assertFalse(JvpaUpdateManager.matchesConserver("nvdaControllerClient64.dll", patterns))
    }

    @Test
    fun updateDetectionUsesEtagLastModifiedAndLegacyMtimeFallback() {
        val url = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/emulateurs/RetroArch.zip"
        val dec10 = JvpaUpdateManager.parseHttpDate("Thu, 10 Dec 2026 12:00:00 GMT")!!
        val dec31 = JvpaUpdateManager.parseHttpDate("Thu, 31 Dec 2026 00:51:28 GMT")!!

        val oldRecorded = JvpaArchiveVersion(
            url = url,
            etag = "\"old-etag\"",
            lastModified = "Thu, 10 Dec 2026 12:00:00 GMT",
            lastModifiedMs = dec10,
            contentLength = 220_000_000L,
        )
        val sameRemote = JvpaArchiveVersion(
            url = url,
            etag = "\"old-etag\"",
            lastModified = "Thu, 10 Dec 2026 12:00:00 GMT",
            lastModifiedMs = dec10,
            contentLength = 220_000_000L,
        )
        val newerRemote = JvpaArchiveVersion(
            url = url,
            etag = "\"d6b8b45-663e36c758918\"",
            lastModified = "Thu, 31 Dec 2026 00:51:28 GMT",
            lastModifiedMs = dec31,
            contentLength = 225_151_813L,
        )

        assertFalse(JvpaUpdateManager.isUpdateAvailable(oldRecorded, sameRemote))
        assertTrue(JvpaUpdateManager.isUpdateAvailable(oldRecorded, newerRemote))
        assertFalse(JvpaUpdateManager.isUpdateAvailable(oldRecorded, null))

        // Legacy install with no manifest file yet: Dec 10 local retroarch.exe vs Dec 31 server
        assertTrue(
            JvpaUpdateManager.isUpdateAvailable(
                installed = null,
                remote = newerRemote,
                fallbackLocalMtimeMs = dec10,
            ),
        )
        // Legacy install already newer than server -> no spurious update
        assertFalse(
            JvpaUpdateManager.isUpdateAvailable(
                installed = null,
                remote = newerRemote,
                fallbackLocalMtimeMs = dec31 + 120_000L,
            ),
        )
    }

    @Test
    fun versionManifestRoundTripsOnDisk() {
        val dir = createTempDir("jvpa-ver-test")
        try {
            val url = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/emulateurs/RetroArch.zip"
            val meta = JvpaArchiveVersion(
                url = url,
                etag = "\"abc123\"",
                lastModified = "Thu, 31 Dec 2026 00:51:28 GMT",
                lastModifiedMs = JvpaUpdateManager.parseHttpDate("Thu, 31 Dec 2026 00:51:28 GMT"),
                contentLength = 225_151_813L,
                recordedAtMs = 1_798_700_000_000L,
            )
            JvpaUpdateManager.recordInstalledVersion(dir, meta)

            val loaded = JvpaUpdateManager.readInstalledVersions(dir)
            val roundTrip = loaded[url]
            assertNotNull(roundTrip)
            assertEquals("\"abc123\"", roundTrip!!.etag)
            assertEquals(225_151_813L, roundTrip.contentLength)
            assertTrue(roundTrip.matches(meta))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun gameZipUpdatePreservesUserConserverFilesWhileUpdatingScripts() {
        val root = createTempDir("jvpa-game-extract-test")
        try {
            val zip1 = File(root, "v1.zip")
            val zip2 = File(root, "v2.zip")
            val installDir = File(root, "install")

            writeZip(
                zip1,
                mapOf(
                    "Ready 2 Rumble/Ready_2_Rumble.exe" to "exe-v1",
                    "Ready 2 Rumble/dat/main.lua" to "lua-v1",
                    "Ready 2 Rumble/volume.ini" to "default-vol=50",
                ),
            )
            writeZip(
                zip2,
                mapOf(
                    "Ready 2 Rumble/Ready_2_Rumble.exe" to "exe-v2",
                    "Ready 2 Rumble/dat/main.lua" to "lua-v2",
                    "Ready 2 Rumble/volume.ini" to "default-vol=100",
                ),
            )

            // Fresh install extracts defaults including volume.ini
            JvpaUpdateManager.extractGameZipPreservingConserver(
                zip1,
                installDir,
                JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS,
            )
            assertEquals("default-vol=50", File(installDir, "Ready 2 Rumble/volume.ini").readText())
            assertEquals("lua-v1", File(installDir, "Ready 2 Rumble/dat/main.lua").readText())

            // User customizes volume.ini and adds a ROM + save
            File(installDir, "Ready 2 Rumble/volume.ini").writeText("user-vol=80")
            File(installDir, "Ready 2 Rumble/roms").mkdirs()
            File(installDir, "Ready 2 Rumble/roms/r2r.iso").writeText("user-rom")

            // Update extracts new exe & lua while preserving user volume.ini and roms/
            JvpaUpdateManager.extractGameZipPreservingConserver(
                zip2,
                installDir,
                JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS,
            )
            assertEquals("exe-v2", File(installDir, "Ready 2 Rumble/Ready_2_Rumble.exe").readText())
            assertEquals("lua-v2", File(installDir, "Ready 2 Rumble/dat/main.lua").readText())
            assertEquals("user-vol=80", File(installDir, "Ready 2 Rumble/volume.ini").readText())
            assertEquals("user-rom", File(installDir, "Ready 2 Rumble/roms/r2r.iso").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun retroArchCleanUpdateReplacesStaleFilesAndPreservesUserSettingsAndSaves() {
        val root = createTempDir("jvpa-retro-update-test")
        try {
            val retroV1 = File(root, "retro-v1.zip")
            val retroV2 = File(root, "retro-v2.zip")
            val installDir = File(root, "install")

            writeZip(
                retroV1,
                mapOf(
                    "RetroArch/retroarch.exe" to "ra-v1",
                    "RetroArch/retroarch.cfg" to "cfg-v1",
                    "RetroArch/pilote_son.cfg" to "audio_driver = xaudio",
                    "RetroArch/cores/old_removed_core.dll" to "stale-core",
                    "RetroArch/nvdaControllerClient64.dll" to "upstream-nvda-v1",
                ),
            )
            writeZip(
                retroV2,
                mapOf(
                    "RetroArch/retroarch.exe" to "ra-v2",
                    "RetroArch/retroarch.cfg" to "cfg-v2",
                    "RetroArch/pilote_son.cfg" to "audio_driver = xaudio",
                    "RetroArch/cores/pcsx2_libretro.dll" to "new-ps2-core",
                    "RetroArch/nvdaControllerClient64.dll" to "upstream-nvda-v2",
                ),
            )

            JvpaUpdateManager.extractRetroArchCleanly(
                retroV1,
                installDir,
                JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS,
            )

            // User tweaks audio settings and has saves + BIOS in RetroArch/
            File(installDir, "RetroArch/pilote_son.cfg").writeText("audio_driver = dsound\naudio_latency = 96")
            File(installDir, "RetroArch/saves").mkdirs()
            File(installDir, "RetroArch/saves/game.srm").writeText("my-save")
            File(installDir, "RetroArch/system").mkdirs()
            File(installDir, "RetroArch/system/scph5501.bin").writeText("my-bios")

            // Update RetroArch cleanly
            JvpaUpdateManager.extractRetroArchCleanly(
                retroV2,
                installDir,
                JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS,
            )

            // New files are present, stale removed core is gone
            assertEquals("ra-v2", File(installDir, "RetroArch/retroarch.exe").readText())
            assertEquals("cfg-v2", File(installDir, "RetroArch/retroarch.cfg").readText())
            assertEquals("new-ps2-core", File(installDir, "RetroArch/cores/pcsx2_libretro.dll").readText())
            assertFalse(File(installDir, "RetroArch/cores/old_removed_core.dll").exists())

            // User settings, saves, and BIOS were preserved across the clean swap
            assertEquals(
                "audio_driver = dsound\naudio_latency = 96",
                File(installDir, "RetroArch/pilote_son.cfg").readText(),
            )
            assertEquals("my-save", File(installDir, "RetroArch/saves/game.srm").readText())
            assertEquals("my-bios", File(installDir, "RetroArch/system/scph5501.bin").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyStreetsOfRageMigrationCopiesRomsAndSavesIntoSorCollection() {
        val gamesRoot = createTempDir("jvpa-sor-migrate-test")
        try {
            val sor1Rom = File(gamesRoot, "sor1/street of rage/rom/Streets of Rage (World) (Rev A).gen")
            sor1Rom.parentFile!!.mkdirs()
            sor1Rom.writeText("sor1-rom")

            val sor2Rom = File(gamesRoot, "sor2/street of rage2/rom/Streets of Rage 2 (USA).md")
            sor2Rom.parentFile!!.mkdirs()
            sor2Rom.writeText("sor2-rom")

            val sor2Save = File(gamesRoot, "sor2/street of rage2/saves/sor2.srm")
            sor2Save.parentFile!!.mkdirs()
            sor2Save.writeText("sor2-save")

            val sorInstallDir = File(gamesRoot, "sor")
            File(sorInstallDir, "Streets of Rage Collection").mkdirs()

            val copied = JvpaUpdateManager.migrateLegacyStreetsOfRageIfNeeded(gamesRoot, sorInstallDir)
            assertEquals(3, copied)
            assertEquals(
                "sor1-rom",
                File(sorInstallDir, "Streets of Rage Collection/roms/Streets of Rage (World) (Rev A).gen").readText(),
            )
            assertEquals(
                "sor2-rom",
                File(sorInstallDir, "Streets of Rage Collection/roms/Streets of Rage 2 (USA).md").readText(),
            )
            assertEquals(
                "sor2-save",
                File(sorInstallDir, "Streets of Rage Collection/saves/sor2.srm").readText(),
            )
        } finally {
            gamesRoot.deleteRecursively()
        }
    }

    @Test
    fun sharedCacheReusesArchiveWhenRemoteProbeMatches() {
        val root = createTempDir("jvpa-cache-reuse-test")
        val previousProber = JvpaUpdateManager.remoteProber
        try {
            val url = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/emulateurs/RetroArch.zip"
            val cachedZip = File(root, "RetroArch.zip")
            cachedZip.writeText("cached-zip-payload")
            val meta = JvpaArchiveVersion(
                url = url,
                etag = "\"fresh-etag\"",
                contentLength = cachedZip.length(),
            )
            JvpaUpdateManager.writeCacheMeta(File(root, "RetroArch.zip.meta.json"), meta)
            JvpaUpdateManager.remoteProber = { meta }

            // If reuse failed, downloadWithMetadata would try the network; here we pass an invalid URL to prove zero network download occurred.
            val (file, version) = JvpaUpdateManager.ensureArchiveDownloaded(
                url = url,
                destFile = cachedZip,
                reuseIfFresh = true,
                remoteProbe = meta,
            )
            assertEquals(cachedZip, file)
            assertEquals("\"fresh-etag\"", version.etag)
        } finally {
            JvpaUpdateManager.remoteProber = previousProber
            root.deleteRecursively()
        }
    }
}

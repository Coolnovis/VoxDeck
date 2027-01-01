package app.gamenative.accessibility.jvpa

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaDeltaUpdaterTest {

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    @Test
    fun deltaUpdateDownloadsOnlyChangedFilesPreservesConserverAndDeletesStale() {
        val root = createTempDir("jvpa-delta-test")
        val prevFetcher = JvpaDeltaUpdater.textFetcher
        val prevDownloader = JvpaDeltaUpdater.fileDownloader
        try {
            val targetDir = File(root, "install")
            val sharedCache = File(root, "delta-cache")

            // Existing install of RetroArch with a customized pilote_son.cfg,
            // an unchanged DLL, an outdated exe, a VoxDeck-patched speech DLL,
            // and a stale removed core.
            val retroDir = File(targetDir, "RetroArch").apply { mkdirs() }
            File(retroDir, "cores").mkdirs()
            File(retroDir, "saves").mkdirs()

            val unchangedContent = "libgcc-same-bytes-0123456789"
            val oldExeContent = "retroarch-v1"
            val newExeContent = "retroarch-v2-updated"
            val upstreamNvdaContent = "upstream-nvda-original"
            val voxdeckNvdaContent = "voxdeck-bridge-dll"

            File(retroDir, "libgcc.dll").writeText(unchangedContent)
            File(retroDir, "retroarch.exe").writeText(oldExeContent)
            File(retroDir, "pilote_son.cfg").writeText("audio_driver = \"dsound\"")
            File(retroDir, "nvdaControllerClient64.dll").writeText(voxdeckNvdaContent)
            File(retroDir, "nvdaControllerClient64.dll.voxdeck.orig").writeText(upstreamNvdaContent)
            File(retroDir, "cores/old_core.dll").writeText("stale-core")
            File(retroDir, "saves/mygame.srm").writeText("user-save")

            val listeJson = """
                {
                  "version": 1,
                  "zip_taille": 100000,
                  "zip_date": 1798678288,
                  "fichiers": [
                    {"c": "RetroArch/libgcc.dll", "t": ${unchangedContent.length}, "h": "${sha256(unchangedContent)}"},
                    {"c": "RetroArch/retroarch.exe", "t": ${newExeContent.length}, "h": "${sha256(newExeContent)}"},
                    {"c": "RetroArch/pilote_son.cfg", "t": 20, "h": "${sha256("audio_driver = xaudio")}"},
                    {"c": "RetroArch/nvdaControllerClient64.dll", "t": ${upstreamNvdaContent.length}, "h": "${sha256(upstreamNvdaContent)}"}
                  ]
                }
            """.trimIndent()

            val downloadedUrls = mutableListOf<String>()
            JvpaDeltaUpdater.textFetcher = { listeJson }
            JvpaDeltaUpdater.fileDownloader = { url, dest ->
                downloadedUrls += url
                when {
                    url.endsWith("retroarch.exe") -> {
                        dest.writeText(newExeContent)
                        true
                    }
                    else -> false
                }
            }

            val zipUrl = "https://jeuxvideopouraveugles.fr/partage/JVPAGames/emulateurs/RetroArch.zip"
            val remote = JvpaArchiveVersion(
                url = zipUrl,
                etag = "\"new-etag\"",
                lastModifiedMs = 1798678288_000L,
                contentLength = 100_000L,
            )

            val applied = JvpaDeltaUpdater.tryApplyDeltaUpdate(
                zipUrl = zipUrl,
                remoteProbe = remote,
                targetDir = targetDir,
                conserverPatterns = JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS,
                sharedDeltaCacheDir = sharedCache,
                label = "RetroArch",
                onProgress = {},
            )

            assertNotNull(applied)
            // ONLY retroarch.exe should have been downloaded!
            // libgcc.dll matched, pilote_son.cfg was conserved, nvdaControllerClient64.dll matched .voxdeck.orig!
            assertEquals(1, downloadedUrls.size)
            assertTrue(downloadedUrls.single().endsWith("/RetroArch/retroarch.exe"))

            assertEquals(newExeContent, File(retroDir, "retroarch.exe").readText())
            assertEquals("audio_driver = \"dsound\"", File(retroDir, "pilote_son.cfg").readText())
            assertEquals(voxdeckNvdaContent, File(retroDir, "nvdaControllerClient64.dll").readText())
            assertEquals("user-save", File(retroDir, "saves/mygame.srm").readText())
            assertFalse("Stale removed core should be deleted", File(retroDir, "cores/old_core.dll").exists())
        } finally {
            JvpaDeltaUpdater.textFetcher = prevFetcher
            JvpaDeltaUpdater.fileDownloader = prevDownloader
            root.deleteRecursively()
        }
    }

    @Test
    fun deltaFallsBackToFullZipOnStaleManifestOrTooMuchDataChanged() {
        val root = createTempDir("jvpa-delta-fallback-test")
        try {
            val targetDir = File(root, "install")
            File(targetDir, "Game").mkdirs()
            val payload = "A".repeat(1000)
            val manifest = JvpaDeltaManifest(
                version = 1,
                zipSize = 1200L,
                zipDateEpochSec = 1798678288L,
                files = listOf(JvpaDeltaEntry("Game/big.bin", payload.length.toLong(), sha256(payload))),
            )

            // 1000 / 1200 > 0.60 -> returns null to trigger full zip download
            assertNull(
                JvpaDeltaUpdater.planDelta(manifest, targetDir, JvpaCatalogConverter.DEFAULT_CONSERVER_PATTERNS),
            )

            // Mismatched zip_taille rejects stale .liste
            val mismatchedRemote = JvpaArchiveVersion(
                url = "https://example.invalid/Game.zip",
                contentLength = 9999L,
                lastModifiedMs = 1798678288_000L,
            )
            assertFalse(JvpaDeltaUpdater.matchesRemoteArchive(manifest, mismatchedRemote))
        } finally {
            root.deleteRecursively()
        }
    }
}

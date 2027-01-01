package app.gamenative.accessibility.jvpa

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaSoundSettingsTest {

    @Test
    fun parseAndSerializeRoundTripUpstreamPiloteSonFormat() {
        val sample = """
            # Réglages du son de RetroArch pour les jeux JVPA
            audio_driver = "dsound"
            video_vsync = "true"
            audio_latency = "128"
            audio_out_rate = "44100"
        """.trimIndent()

        val parsed = JvpaSoundSettings.parse(sample)
        assertEquals("dsound", parsed.audioDriver)
        assertTrue(parsed.videoVsync)
        assertEquals(128, parsed.audioLatencyMs)
        assertEquals(44100, parsed.audioOutRateHz)

        val serialized = parsed.toConfigText()
        assertEquals(parsed, JvpaSoundSettings.parse(serialized))
    }

    @Test
    fun recommendedDefaultsMatchUpstreamRetroArch() {
        val rec = JvpaSoundSettings.RECOMMENDED
        assertEquals("xaudio", rec.audioDriver)
        assertFalse(rec.videoVsync)
        assertEquals(64, rec.audioLatencyMs)
        assertEquals(48000, rec.audioOutRateHz)
    }

    @Test
    fun saveAndApplyToRootWritesMasterAndAllInstalledRetroArchDirs() {
        val root = createTempDir("jvpa-sound-test")
        try {
            val gameA = File(root, "fireemblem/RetroArch").apply { mkdirs() }
            val gameB = File(root, "sor/RetroArch").apply { mkdirs() }
            // Non-RetroArch folder should be untouched
            val nonRetro = File(root, "other").apply { mkdirs() }

            val custom = JvpaSoundSettings(
                audioDriver = "wasapi",
                videoVsync = false,
                audioLatencyMs = 96,
                audioOutRateHz = 44100,
            )
            val count = JvpaSoundSettings.saveAndApplyToRoot(root, custom)
            assertEquals(2, count)
            assertEquals(custom, JvpaSoundSettings.loadFromRoot(root))
            assertEquals(custom, JvpaSoundSettings.parse(File(gameA, "pilote_son.cfg").readText()))
            assertEquals(custom, JvpaSoundSettings.parse(File(gameB, "pilote_son.cfg").readText()))
            assertFalse(File(nonRetro, "RetroArch/pilote_son.cfg").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

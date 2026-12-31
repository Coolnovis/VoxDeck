package app.gamenative.accessibility.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class VoxDeckSpeechRouterSettingsTest {

    @Test
    fun `useSystemTtsSettings true follows system speed and ignores custom slider`() {
        assertEquals(
            2.25f,
            resolveEffectiveTtsRate(
                useSystemTtsSettings = true,
                systemRate = 2.25f,
                customRate = 0.75f,
            ),
            0.001f,
        )
        assertEquals(
            1.35f,
            resolveEffectiveTtsPitch(
                useSystemTtsSettings = true,
                systemPitch = 1.35f,
                customPitch = 0.8f,
            ),
            0.001f,
        )
    }

    @Test
    fun `useSystemTtsSettings false applies custom speed and pitch`() {
        assertEquals(
            1.8f,
            resolveEffectiveTtsRate(
                useSystemTtsSettings = false,
                systemRate = 1.0f,
                customRate = 1.8f,
            ),
            0.001f,
        )
        assertEquals(
            1.2f,
            resolveEffectiveTtsPitch(
                useSystemTtsSettings = false,
                systemPitch = 1.0f,
                customPitch = 1.2f,
            ),
            0.001f,
        )
    }

    @Test
    fun `important announcement wait scales with words and slower rates`() {
        assertEquals(0L, estimateAnnouncementDurationMs("   ", 1.0f))
        val sentence = "Installing Test Game without its setup window. When it has finished, exit, " +
            "then play Test Game again to start the game."
        val normal = estimateAnnouncementDurationMs(sentence, 1.0f)
        val slow = estimateAnnouncementDurationMs(sentence, 0.5f)
        val fast = estimateAnnouncementDurationMs(sentence, 2.0f)
        assertEquals(normal * 2, slow)
        assertEquals(normal / 2, fast)
        assertEquals(21 * 450L + 1_500L, normal)
    }

    @Test
    fun `relative utterance multiplier scales and clamps safely`() {
        assertEquals(
            2.4f,
            resolveEffectiveTtsRate(
                useSystemTtsSettings = true,
                systemRate = 2.0f,
                customRate = 1.0f,
                utteranceRelativeRate = 1.2f,
            ),
            0.001f,
        )
        assertEquals(
            4.0f,
            resolveEffectiveTtsRate(
                useSystemTtsSettings = false,
                systemRate = 1.0f,
                customRate = 3.0f,
                utteranceRelativeRate = 2.0f,
            ),
            0.001f,
        )
        assertEquals(
            0.25f,
            resolveEffectiveTtsRate(
                useSystemTtsSettings = false,
                systemRate = 1.0f,
                customRate = 0.5f,
                utteranceRelativeRate = 0.1f,
            ),
            0.001f,
        )
    }
}

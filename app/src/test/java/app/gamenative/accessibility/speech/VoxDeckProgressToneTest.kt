package app.gamenative.accessibility.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxDeckProgressToneTest {

    @Test
    fun `tone pitch follows the NVDA formula from 110 hz`() {
        assertEquals(110.0, VoxDeckProgressTone.frequencyForPercent(0), 0.001)
        assertEquals(220.0, VoxDeckProgressTone.frequencyForPercent(25), 0.001)
        assertEquals(440.0, VoxDeckProgressTone.frequencyForPercent(50), 0.001)
        assertEquals(880.0, VoxDeckProgressTone.frequencyForPercent(75), 0.001)
        assertEquals(1760.0, VoxDeckProgressTone.frequencyForPercent(100), 0.001)
        var previous = 0.0
        for (percent in 0..100 step 5) {
            val current = VoxDeckProgressTone.frequencyForPercent(percent)
            assertTrue("pitch must not fall at $percent percent", current >= previous)
            previous = current
        }
    }

    @Test
    fun `percent is clamped to 0 through 100`() {
        assertEquals(
            VoxDeckProgressTone.frequencyForPercent(0),
            VoxDeckProgressTone.frequencyForPercent(-20),
            0.001,
        )
        assertEquals(
            VoxDeckProgressTone.frequencyForPercent(100),
            VoxDeckProgressTone.frequencyForPercent(180),
            0.001,
        )
    }

    @Test
    fun `tone is a 40 ms 16 bit stereo 44100 hz sine buffer`() {
        val pcm = VoxDeckProgressTone.buildTone(50)
        val frames = 44100 * 40 / 1000
        assertEquals(frames * 2, pcm.size)
        assertEquals(frames * 2 * 2, pcm.size * 2)
        val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("peak $peak should be near half scale", peak in 15000..17000)
        for (frame in 0 until frames) {
            assertEquals(pcm[frame * 2], pcm[frame * 2 + 1])
        }
    }

    @Test
    fun `progress output mode decides beep and speech`() {
        assertEquals(ProgressOutput(beep = true, speech = true), progressOutputFor(ProgressOutputMode.BOTH))
        assertEquals(ProgressOutput(beep = true, speech = false), progressOutputFor(ProgressOutputMode.BEEP))
        assertEquals(ProgressOutput(beep = false, speech = true), progressOutputFor(ProgressOutputMode.SPEECH))
        assertTrue(progressOutputFor(ProgressOutputMode.BOTH).beep)
        assertTrue(progressOutputFor(ProgressOutputMode.BOTH).speech)
        assertTrue(progressOutputFor(ProgressOutputMode.BEEP).beep)
        assertFalse(progressOutputFor(ProgressOutputMode.BEEP).speech)
        assertFalse(progressOutputFor(ProgressOutputMode.SPEECH).beep)
        assertTrue(progressOutputFor(ProgressOutputMode.SPEECH).speech)
    }

    @Test
    fun `progress output mode parses wire names and defaults to beep`() {
        assertEquals(ProgressOutputMode.BOTH, ProgressOutputMode.parse("both"))
        assertEquals(ProgressOutputMode.BEEP, ProgressOutputMode.parse("beep"))
        assertEquals(ProgressOutputMode.SPEECH, ProgressOutputMode.parse("speech"))
        assertEquals(ProgressOutputMode.SPEECH, ProgressOutputMode.parse("speak"))
        assertEquals(ProgressOutputMode.BEEP, ProgressOutputMode.parse(""))
        assertEquals(ProgressOutputMode.BEEP, ProgressOutputMode.parse("unknown"))
    }
}

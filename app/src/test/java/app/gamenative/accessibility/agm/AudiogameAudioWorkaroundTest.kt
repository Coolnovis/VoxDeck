package app.gamenative.accessibility.agm

import org.junit.Assert.assertEquals
import org.junit.Test

class AudiogameAudioWorkaroundTest {

    @Test
    fun `no recipe or container opt-in keeps the selected driver`() {
        assertEquals("pulseaudio", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "", ""))
        assertEquals("alsa", AudiogameAudioWorkaround.resolveAudioDriver("alsa", "", ""))
    }

    @Test
    fun `recipe opt-in switches the launch to alsa`() {
        assertEquals("alsa", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "", "alsa"))
    }

    @Test
    fun `container flag overrides the recipe and stays opt-in`() {
        assertEquals("alsa", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "alsa", ""))
        assertEquals("pulseaudio", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "pulseaudio", "alsa"))
        assertEquals("pulseaudio", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "pulseaudio", ""))
    }

    @Test
    fun `invalid overrides are ignored`() {
        assertEquals("pulseaudio", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "bogus", "nope"))
        assertEquals("alsa", AudiogameAudioWorkaround.resolveAudioDriver("pulseaudio", "bogus", "alsa"))
    }
}

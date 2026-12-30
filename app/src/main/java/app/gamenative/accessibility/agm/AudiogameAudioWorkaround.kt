package app.gamenative.accessibility.agm

import android.content.Context
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import java.io.File
import timber.log.Timber

/**
 * Narrow Wine audio workaround keyed on an install recipe (`audioWorkaround`) or a container
 * extra (`audioWorkaround`), never on a game name. Empty means normal container behavior, so the
 * workaround is off unless a recipe or container explicitly opts in.
 *
 * RS Games bundles sound_lib/BASS 2.4.16. Right after BASS_ChannelPlay it calls
 * BASS_ChannelUpdate; BASS returns error 14 (BASS_ERROR_ALREADY, "the channel is already being
 * updated") if its automatic update thread is still updating that stream. The race shows up with
 * Wine's PulseAudio path on the phone, so the RS Games recipe opts into ALSA for that launch.
 */
object AudiogameAudioWorkaround {
    const val EXTRA = "audioWorkaround"
    private val VALID_DRIVERS = setOf("alsa", "pulseaudio", "disabled")

    internal fun resolveAudioDriver(selectedDriver: String, containerOverride: String, recipeOverride: String): String {
        val containerDriver = containerOverride.trim().takeIf { it in VALID_DRIVERS }
        val recipeDriver = recipeOverride.trim().takeIf { it in VALID_DRIVERS }
        return containerDriver ?: recipeDriver ?: selectedDriver
    }

    private fun recipeOverride(context: Context, container: Container): String {
        val gameDir = ContainerUtils.getADrivePath(container.drives)?.let(::File) ?: return ""
        if (!gameDir.isDirectory || !AudiogameInstaller.isAudiogameFolder(context, gameDir.absolutePath)) return ""
        return AudiogameCatalog.load(context).firstOrNull { it.id == gameDir.name }?.audioWorkaround.orEmpty()
    }

    fun audioDriverForLaunch(context: Context, container: Container, selectedDriver: String): String {
        val resolved = resolveAudioDriver(
            selectedDriver = selectedDriver,
            containerOverride = container.getExtra(EXTRA),
            recipeOverride = recipeOverride(context, container),
        )
        if (resolved != selectedDriver) {
            Timber.i("[VoxDeckAGM] Audio workaround for %s: %s -> %s", container.id, selectedDriver, resolved)
        }
        return resolved
    }
}

package app.gamenative.accessibility.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.math.sin
import timber.log.Timber

/** Output choice for one setup progress update, like NVDA's progress bar output mode. */
internal enum class ProgressOutputMode(val wireName: String) {
    BOTH("both"),
    BEEP("beep"),
    SPEECH("speech");

    companion object {
        fun parse(raw: String?): ProgressOutputMode =
            when (raw?.trim()?.lowercase()) {
                "both" -> BOTH
                "speech", "speak" -> SPEECH
                "beep" -> BEEP
                else -> BEEP
            }
    }
}

internal data class ProgressOutput(val beep: Boolean, val speech: Boolean)

internal fun progressOutputFor(mode: ProgressOutputMode): ProgressOutput = when (mode) {
    ProgressOutputMode.BOTH -> ProgressOutput(beep = true, speech = true)
    ProgressOutputMode.BEEP -> ProgressOutput(beep = true, speech = false)
    ProgressOutputMode.SPEECH -> ProgressOutput(beep = false, speech = true)
}

/**
 * Short NVDA-style progress tone: a 40 ms, 16-bit stereo, 44100 Hz sine wave whose pitch is
 * 110 Hz * 2 ^ (percent / 25) (same formula as NVDA's progress bar beep). Each tone plays on its
 * own AudioTrack on a background thread, so it mixes with speech instead of interrupting it.
 */
internal object VoxDeckProgressTone {
    const val SAMPLE_RATE = 44100
    const val DURATION_MS = 40
    const val CHANNEL_COUNT = 2
    const val MIN_FREQUENCY_HZ = 110.0
    const val AMPLITUDE = 0.5
    private const val FADE_MS = 2
    private const val RELEASE_WAIT_MS = 60L

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "voxdeck-progress-tone").apply { isDaemon = true }
    }

    internal fun frequencyForPercent(percent: Int): Double {
        val clamped = percent.coerceIn(0, 100)
        return MIN_FREQUENCY_HZ * 2.0.pow(clamped / 25.0)
    }

    internal fun toneFrames(): Int = SAMPLE_RATE * DURATION_MS / 1000

    internal fun buildTone(percent: Int): ShortArray {
        val frames = toneFrames()
        val frequency = frequencyForPercent(percent)
        val fadeFrames = (SAMPLE_RATE * FADE_MS / 1000).coerceAtMost(frames / 2)
        val pcm = ShortArray(frames * CHANNEL_COUNT)
        for (frame in 0 until frames) {
            val envelope = when {
                frame < fadeFrames -> frame.toDouble() / fadeFrames
                frame >= frames - fadeFrames -> (frames - 1 - frame).toDouble() / fadeFrames
                else -> 1.0
            }
            val sample = (
                sin(2.0 * Math.PI * frequency * frame / SAMPLE_RATE) *
                    envelope * Short.MAX_VALUE * AMPLITUDE
                ).toInt().toShort()
            val index = frame * CHANNEL_COUNT
            pcm[index] = sample
            pcm[index + 1] = sample
        }
        return pcm
    }

    fun play(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        try {
            executor.execute { playNow(clamped) }
        } catch (error: Exception) {
            Timber.w(error, "[VoxDeckBridge] Progress tone queue failed percent=%d", clamped)
        }
    }

    private fun playNow(percent: Int) {
        val frequency = frequencyForPercent(percent)
        val pcm = buildTone(percent)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        } catch (error: Exception) {
            Timber.w(error, "[VoxDeckBridge] Progress tone unavailable percent=%d", percent)
            return
        }
        val initState = track.state
        if (initState == AudioTrack.STATE_UNINITIALIZED) {
            Timber.w("[VoxDeckBridge] Progress tone uninitialized percent=%d hz=%.1f", percent, frequency)
            runCatching { track.release() }
            return
        }
        try {
            // A MODE_STATIC AudioTrack starts in STATE_NO_STATIC_DATA. The first full write moves
            // it to STATE_INITIALIZED and fills the static buffer that play() sends to the mixer.
            val written = track.write(pcm, 0, pcm.size)
            if (written != pcm.size) {
                Timber.w(
                    "[VoxDeckBridge] Progress tone write failed percent=%d written=%d expected=%d",
                    percent,
                    written,
                    pcm.size,
                )
                return
            }
            val readyState = track.state
            if (readyState != AudioTrack.STATE_INITIALIZED) {
                Timber.w("[VoxDeckBridge] Progress tone not ready percent=%d state=%d", percent, readyState)
                return
            }
            track.play()
            Timber.d(
                "[VoxDeckBridge] Progress tone percent=%d hz=%.1f initState=%d written=%d",
                percent,
                frequency,
                initState,
                written,
            )
            Thread.sleep(DURATION_MS + RELEASE_WAIT_MS)
        } catch (error: Exception) {
            Timber.w(error, "[VoxDeckBridge] Progress tone failed percent=%d", percent)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }
}

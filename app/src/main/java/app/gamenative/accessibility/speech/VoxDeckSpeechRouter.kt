package app.gamenative.accessibility.speech

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityManager
import fyi.quin.backtalk.speech.ISpeechControl as BackTalkSpeechControl
import io.github.aaron_gh.sandfly.speech.ISpeechControl as SandFlySpeechControl
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Resolves the effective Android TextToSpeech rate.
 * When [useSystemTtsSettings] is true, VoxDeck follows Android's system TTS speed rather than
 * overriding it with VoxDeck's custom slider. Caller [utteranceRelativeRate] (e.g. from SAPI)
 * is applied as a relative multiplier.
 */
internal fun resolveEffectiveTtsRate(
    useSystemTtsSettings: Boolean,
    systemRate: Float,
    customRate: Float,
    utteranceRelativeRate: Float = 1.0f,
): Float {
    val base = if (useSystemTtsSettings) systemRate else customRate
    return (base * utteranceRelativeRate).coerceIn(0.25f, 4.0f)
}

/**
 * Resolves the effective Android TextToSpeech pitch.
 * When [useSystemTtsSettings] is true, VoxDeck follows Android's system TTS pitch rather than
 * overriding it with VoxDeck's custom pitch slider.
 */
internal fun resolveEffectiveTtsPitch(
    useSystemTtsSettings: Boolean,
    systemPitch: Float,
    customPitch: Float,
    utteranceRelativePitch: Float = 1.0f,
): Float {
    val base = if (useSystemTtsSettings) systemPitch else customPitch
    return (base * utteranceRelativePitch).coerceIn(0.25f, 4.0f)
}

/** Conservative time for an important announcement to finish at [rate], with a short tail buffer. */
internal fun estimateAnnouncementDurationMs(text: String, rate: Float = 1.0f): Long {
    val words = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    if (words == 0) return 0L
    val base = 1_500L + words.toLong() * 450L
    val speed = rate.coerceIn(0.25f, 4.0f)
    return (base / speed).toLong().coerceIn(1_500L, 180_000L)
}

/**
 * Mirrors SandFly / BackTalk's SpeechControlPolicy.RateLimiter (5-utterance burst,
 * 1 utterance per second refill) with trailing-edge coalescing so rapid menu swipes
 * are never silently dropped on the floor by the screen reader's spam guard.
 */
internal class SandFlySpeechCoalescer(
    private val burst: Int = DEFAULT_BURST,
    private val refillMs: Long = DEFAULT_REFILL_MS,
) {
    data class PendingUtterance(
        val text: String,
        val interrupt: Boolean,
        val rate: Float,
        val pitch: Float,
        val volume: Float,
    )

    sealed class Action {
        data class SpeakNow(val utterance: PendingUtterance) : Action()
        data class ScheduleFlush(val delayMs: Long) : Action()
    }

    private var tokens: Double = burst.toDouble()
    private var updatedMs: Long = -1L
    private var pending: PendingUtterance? = null

    @Synchronized
    fun submit(utterance: PendingUtterance, nowMs: Long): Action {
        refillLocked(nowMs)
        if (pending == null && tokens >= 1.0) {
            tokens -= 1.0
            return Action.SpeakNow(utterance)
        }
        pending = mergeLocked(pending, utterance)
        val waitMs = waitUntilNextTokenLocked()
        return Action.ScheduleFlush(waitMs)
    }

    @Synchronized
    fun flushIfReady(nowMs: Long): Action? {
        val current = pending ?: return null
        refillLocked(nowMs)
        if (tokens >= 1.0) {
            tokens -= 1.0
            pending = null
            return Action.SpeakNow(current)
        }
        return Action.ScheduleFlush(waitUntilNextTokenLocked())
    }

    @Synchronized
    fun clearPending() {
        pending = null
    }

    private fun refillLocked(nowMs: Long) {
        if (updatedMs < 0L) {
            updatedMs = nowMs
            return
        }
        val elapsed = (nowMs - updatedMs).coerceAtLeast(0L)
        if (elapsed > 0L) {
            tokens = (tokens + elapsed.toDouble() / refillMs).coerceAtMost(burst.toDouble())
            updatedMs = nowMs
        }
    }

    private fun waitUntilNextTokenLocked(): Long {
        val needed = (1.0 - tokens).coerceAtLeast(0.0)
        return ceil(needed * refillMs).toLong().coerceAtLeast(25L)
    }

    private fun mergeLocked(existing: PendingUtterance?, incoming: PendingUtterance): PendingUtterance {
        if (existing == null || incoming.interrupt) {
            // During fast scrolling (interrupt=true), always keep the latest item the user landed on.
            return incoming
        }
        val combined = if (existing.text.endsWith(".") || existing.text.endsWith("!") || existing.text.endsWith("?")) {
            "${existing.text} ${incoming.text}"
        } else {
            "${existing.text}. ${incoming.text}"
        }
        return incoming.copy(
            text = combined,
            interrupt = existing.interrupt,
        )
    }

    companion object {
        // SandFly's SpeechControlPolicy uses burst=5, refillMs=1000L.
        // We add a 35ms safety margin so clock/binder jitter never triggers a rejected speak.
        const val DEFAULT_BURST = 5
        const val DEFAULT_REFILL_MS = 1035L
    }
}

/**
 * Routes speech from Windows/Linux games and VoxDeck's own accessibility feedback to:
 *   1. SandFly's ISpeechControl AIDL service (default, with smart rate-limit coalescing)
 *   2. BackTalk's ISpeechControl AIDL service (with smart rate-limit coalescing)
 *   3. Direct Android TextToSpeech (optional zero-rate-limit mode, and universal fallback)
 */
object VoxDeckSpeechRouter {

    enum class ActiveBackend {
        SANDFLY,
        BACKTALK,
        ANDROID_TTS,
        NONE,
    }

    enum class DetectedScreenReader {
        SANDFLY,
        BACKTALK,
        TALKBACK,
        OTHER,
        NONE,
    }

    enum class PreferredBackend(val prefValue: String, val label: String) {
        SCREEN_READER("screen_reader", "SandFly / BackTalk (Smart Coalescing)"),
        ANDROID_TTS("android_tts", "Direct Android TTS (Unlimited Speed)"),
        ;

        companion object {
            fun fromPref(value: String?): PreferredBackend =
                entries.firstOrNull { it.prefValue == value } ?: SCREEN_READER
        }
    }

    data class TtsEngineOption(
        val packageName: String,
        val label: String,
    )

    data class TtsVoiceOption(
        val name: String,
        val displayLabel: String,
        val localeTag: String,
        val isNetworkRequired: Boolean,
    )

    private const val PREFS_NAME = "voxdeck_speech_prefs"
    private const val KEY_PREFERRED_BACKEND = "preferred_backend"
    private const val KEY_USE_SYSTEM_TTS = "use_system_tts_settings"
    private const val KEY_TTS_ENGINE = "tts_engine_package"
    private const val KEY_TTS_VOICE = "tts_voice_name"
    private const val KEY_SPEECH_RATE = "speech_rate"
    private const val KEY_SPEECH_PITCH = "speech_pitch"

    private const val SANDFLY_PACKAGE = "io.github.aaron_gh.sandfly"
    private const val SANDFLY_SPEECH_ACTION = "io.github.aaron_gh.sandfly.action.SPEECH_CONTROL"
    private const val BACKTALK_PACKAGE = "fyi.quin.backtalk"
    private const val BACKTALK_SPEECH_ACTION = "fyi.quin.backtalk.action.SPEECH_CONTROL"
    private const val BACKTALK_SPEECH_DESCRIPTOR = "fyi.quin.backtalk.speech.ISpeechControl"
    private const val MAX_HISTORY = 50

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var sandFlySpeech: SandFlySpeechControl? = null

    // SandFly <= 0.7.0 exposed fyi.quin.backtalk.speech.ISpeechControl under io.github.aaron_gh.sandfly.
    @Volatile
    private var sandFlyLegacySpeech: BackTalkSpeechControl? = null

    @Volatile
    private var backTalkSpeech: BackTalkSpeechControl? = null

    // Whether bindService accepted each request, and why the last attempt failed, so the
    // speech test can say what is wrong instead of going silent.
    @Volatile
    private var sandFlyBindAccepted: Boolean = false

    @Volatile
    private var backTalkBindAccepted: Boolean = false

    @Volatile
    private var lastBindProblem: String? = null

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var lastAppliedTtsRate: Float = Float.NaN

    @Volatile
    private var lastAppliedTtsPitch: Float = Float.NaN

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    var preferredBackend: PreferredBackend = PreferredBackend.SCREEN_READER
        private set

    @Volatile
    var useSystemTtsSettings: Boolean = true
        private set

    @Volatile
    var ttsEnginePackage: String = ""
        private set

    @Volatile
    var ttsVoiceName: String = ""
        private set

    @Volatile
    var speechRate: Float = 1.0f

    @Volatile
    var speechPitch: Float = 1.0f

    @Volatile
    var speechVolume: Float = 1.0f

    @Volatile
    private var importantAnnouncementActive: Boolean = false

    private val history = CopyOnWriteArrayList<String>()
    private val coalescer = SandFlySpeechCoalescer()
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val flushRunnable = Runnable { performScheduledFlush() }

    private val sandFlyConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val descriptor = runCatching { service?.interfaceDescriptor }.getOrNull()
            if (descriptor == BACKTALK_SPEECH_DESCRIPTOR) {
                sandFlySpeech = null
                sandFlyLegacySpeech = BackTalkSpeechControl.Stub.asInterface(service)
            } else {
                sandFlyLegacySpeech = null
                sandFlySpeech = SandFlySpeechControl.Stub.asInterface(service)
            }
            Timber.i("[VoxDeckSpeech] Connected to SandFly ISpeechControl (descriptor=%s)", descriptor)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sandFlySpeech = null
            sandFlyLegacySpeech = null
            Timber.i("[VoxDeckSpeech] Disconnected from SandFly ISpeechControl")
        }

        override fun onBindingDied(name: ComponentName?) {
            sandFlySpeech = null
            sandFlyLegacySpeech = null
            sandFlyBindAccepted = false
            lastBindProblem = "the connection to SandFly ended"
            Timber.w("[VoxDeckSpeech] SandFly binding died")
            appContext?.let { runCatching { it.unbindService(this) } }
        }

        override fun onNullBinding(name: ComponentName?) {
            sandFlyBindAccepted = false
            lastBindProblem = "SandFly refused the connection"
            Timber.w("[VoxDeckSpeech] SandFly returned a null binding")
            appContext?.let { runCatching { it.unbindService(this) } }
        }
    }

    private val backTalkConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            backTalkSpeech = BackTalkSpeechControl.Stub.asInterface(service)
            Timber.i("[VoxDeckSpeech] Connected to BackTalk ISpeechControl")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            backTalkSpeech = null
            Timber.i("[VoxDeckSpeech] Disconnected from BackTalk ISpeechControl")
        }

        override fun onBindingDied(name: ComponentName?) {
            backTalkSpeech = null
            backTalkBindAccepted = false
            lastBindProblem = "the connection to Backtalk ended"
            Timber.w("[VoxDeckSpeech] BackTalk binding died")
            appContext?.let { runCatching { it.unbindService(this) } }
        }

        override fun onNullBinding(name: ComponentName?) {
            backTalkBindAccepted = false
            lastBindProblem = "Backtalk refused the connection"
            Timber.w("[VoxDeckSpeech] BackTalk returned a null binding")
            appContext?.let { runCatching { it.unbindService(this) } }
        }
    }

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val ctx = context.applicationContext
        appContext = ctx
        initialized = true

        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        preferredBackend = PreferredBackend.fromPref(prefs.getString(KEY_PREFERRED_BACKEND, null))
        useSystemTtsSettings = prefs.getBoolean(KEY_USE_SYSTEM_TTS, true)
        ttsEnginePackage = prefs.getString(KEY_TTS_ENGINE, "")?.trim().orEmpty()
        ttsVoiceName = prefs.getString(KEY_TTS_VOICE, "")?.trim().orEmpty()
        speechRate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 3.0f)
        speechPitch = prefs.getFloat(KEY_SPEECH_PITCH, 1.0f).coerceIn(0.5f, 2.0f)

        bindScreenReaderSpeech(ctx)
        initAndroidTts(ctx)
    }

    fun setPreferredBackend(context: Context, backend: PreferredBackend) {
        preferredBackend = backend
        coalescer.clearPending()
        mainHandler.removeCallbacks(flushRunnable)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_BACKEND, backend.prefValue)
            .apply()
        if (backend == PreferredBackend.SCREEN_READER) {
            reconnectIfNeeded(context)
        }
    }

    fun setUseSystemTtsSettings(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext
        init(ctx)
        useSystemTtsSettings = enabled
        lastAppliedTtsRate = Float.NaN
        lastAppliedTtsPitch = Float.NaN
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_USE_SYSTEM_TTS, enabled)
            .apply()
        reinitAndroidTts(ctx)
    }

    fun setTtsEngine(context: Context, enginePackage: String) {
        val ctx = context.applicationContext
        init(ctx)
        val trimmed = enginePackage.trim()
        val engineChanged = trimmed != ttsEnginePackage
        ttsEnginePackage = trimmed
        if (engineChanged) {
            ttsVoiceName = ""
        }
        val editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TTS_ENGINE, trimmed)
        if (engineChanged) {
            editor.putString(KEY_TTS_VOICE, "")
        }
        editor.apply()
        reinitAndroidTts(ctx)
    }

    fun setTtsVoice(context: Context, voiceName: String) {
        val ctx = context.applicationContext
        init(ctx)
        val trimmed = voiceName.trim()
        ttsVoiceName = trimmed
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TTS_VOICE, trimmed)
            .apply()
        if (!useSystemTtsSettings) {
            applyConfiguredVoice(tts)
        }
    }

    fun setSavedSpeechRate(context: Context, rate: Float) {
        val clamped = rate.coerceIn(0.5f, 3.0f)
        speechRate = clamped
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPEECH_RATE, clamped)
            .apply()
    }

    fun setSavedSpeechPitch(context: Context, pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 2.0f)
        speechPitch = clamped
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPEECH_PITCH, clamped)
            .apply()
    }

    fun detectActiveScreenReader(context: Context): DetectedScreenReader {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return DetectedScreenReader.NONE
        val services = runCatching {
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN)
        }.getOrDefault(emptyList())
        if (services.isEmpty()) return DetectedScreenReader.NONE
        val ids = services.mapNotNull { info ->
            val pkg = info.resolveInfo?.serviceInfo?.packageName
            listOfNotNull(info.id, pkg).joinToString("|").lowercase()
        }
        return when {
            ids.any { it.contains(SANDFLY_PACKAGE) } -> DetectedScreenReader.SANDFLY
            ids.any { it.contains(BACKTALK_PACKAGE) } -> DetectedScreenReader.BACKTALK
            ids.any { it.contains("com.google.android.marvin.talkback") || it.contains("talkback") } ->
                DetectedScreenReader.TALKBACK
            else -> DetectedScreenReader.OTHER
        }
    }

    fun availableTtsEngines(): List<TtsEngineOption> {
        val engineList = runCatching { tts?.engines }.getOrNull() ?: return emptyList()
        return engineList
            .mapNotNull { info ->
                val pkg = info.name ?: return@mapNotNull null
                val label = info.label?.takeIf { it.isNotBlank() } ?: pkg
                TtsEngineOption(packageName = pkg, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun availableTtsVoices(): List<TtsVoiceOption> {
        val voiceSet = runCatching { tts?.voices }.getOrNull() ?: return emptyList()
        val defaultLang = Locale.getDefault().language
        return voiceSet
            .map { voice ->
                val localeTag = voice.locale?.toLanguageTag().orEmpty()
                val localeDisplay = voice.locale?.displayName?.takeIf { it.isNotBlank() } ?: localeTag
                val qualityNote = if (voice.isNetworkConnectionRequired) "Network" else "Local"
                val label = buildString {
                    append(voice.name)
                    if (localeDisplay.isNotBlank()) append(" ($localeDisplay, $qualityNote)")
                }
                TtsVoiceOption(
                    name = voice.name,
                    displayLabel = label,
                    localeTag = localeTag,
                    isNetworkRequired = voice.isNetworkConnectionRequired,
                )
            }
            .sortedWith(
                compareBy<TtsVoiceOption>(
                    { !it.localeTag.lowercase().startsWith(defaultLang.lowercase()) },
                    { it.isNetworkRequired },
                    { it.displayLabel.lowercase() },
                ),
            )
    }

    private fun tryBindSandFly(ctx: Context): Boolean {
        var accepted = try {
            val intent = Intent(SANDFLY_SPEECH_ACTION).setPackage(SANDFLY_PACKAGE)
            ctx.bindService(intent, sandFlyConnection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            Timber.w(e, "[VoxDeckSpeech] SandFly refused the bind")
            lastBindProblem = "Android blocked the connection because VoxDeck lacks SandFly's speak permission"
            false
        } catch (e: Exception) {
            Timber.d(e, "[VoxDeckSpeech] SandFly bindService unavailable")
            false
        }
        // A refused bindService still holds the connection, so release it before trying fallback/another service.
        if (!accepted) runCatching { ctx.unbindService(sandFlyConnection) }

        // Fallback for SandFly <= 0.7.0 which used the legacy action on io.github.aaron_gh.sandfly.
        if (!accepted) {
            accepted = try {
                val legacyIntent = Intent(BACKTALK_SPEECH_ACTION).setPackage(SANDFLY_PACKAGE)
                ctx.bindService(legacyIntent, sandFlyConnection, Context.BIND_AUTO_CREATE)
            } catch (e: SecurityException) {
                Timber.w(e, "[VoxDeckSpeech] SandFly legacy bind refused")
                lastBindProblem = "Android blocked the connection because VoxDeck lacks SandFly's speak permission"
                false
            } catch (e: Exception) {
                Timber.d(e, "[VoxDeckSpeech] SandFly legacy bindService unavailable")
                false
            }
            if (!accepted) runCatching { ctx.unbindService(sandFlyConnection) }
        }
        return accepted
    }

    private fun tryBindBackTalk(ctx: Context): Boolean {
        val accepted = try {
            val intent = Intent(BACKTALK_SPEECH_ACTION).setPackage(BACKTALK_PACKAGE)
            ctx.bindService(intent, backTalkConnection, Context.BIND_AUTO_CREATE).also { ok ->
                if (!ok && lastBindProblem == null) {
                    lastBindProblem = "Backtalk isn't installed, or this version can't take speech from apps"
                }
            }
        } catch (e: SecurityException) {
            Timber.w(e, "[VoxDeckSpeech] BackTalk refused the bind")
            lastBindProblem = "Android blocked the connection because VoxDeck lacks Backtalk's speak permission"
            false
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckSpeech] BackTalk bindService unavailable")
            if (lastBindProblem == null) {
                lastBindProblem = "connecting to Backtalk failed: ${e.javaClass.simpleName}"
            }
            false
        }
        if (!accepted) runCatching { ctx.unbindService(backTalkConnection) }
        return accepted
    }

    private fun bindScreenReaderSpeech(ctx: Context) {
        lastBindProblem = null
        val activeReader = detectActiveScreenReader(ctx)
        if (activeReader == DetectedScreenReader.BACKTALK) {
            backTalkBindAccepted = tryBindBackTalk(ctx)
            if (!backTalkBindAccepted) {
                sandFlyBindAccepted = tryBindSandFly(ctx)
            } else {
                sandFlyBindAccepted = false
            }
        } else {
            sandFlyBindAccepted = tryBindSandFly(ctx)
            if (!sandFlyBindAccepted) {
                backTalkBindAccepted = tryBindBackTalk(ctx)
            } else {
                backTalkBindAccepted = false
            }
        }
    }

    /**
     * Binds again when no screen reader speech service is connected or connecting, for example
     * after Backtalk or SandFly was installed, updated or restarted while VoxDeck was running.
     */
    @Synchronized
    fun reconnectIfNeeded(context: Context) {
        init(context)
        val ctx = appContext ?: return
        if (hasConnectedScreenReader()) return
        if (sandFlyBindAccepted || backTalkBindAccepted) return
        bindScreenReaderSpeech(ctx)
    }

    /**
     * Unbinds any stale or previously preferred service and rebinds based on whichever
     * screen reader is currently enabled.
     */
    @Synchronized
    fun forceReconnectScreenReader(context: Context) {
        init(context)
        val ctx = appContext ?: return
        sandFlySpeech = null
        sandFlyLegacySpeech = null
        backTalkSpeech = null
        sandFlyBindAccepted = false
        backTalkBindAccepted = false
        runCatching { ctx.unbindService(sandFlyConnection) }
        runCatching { ctx.unbindService(backTalkConnection) }
        bindScreenReaderSpeech(ctx)
    }

    private fun hasConnectedScreenReader(): Boolean =
        sandFlySpeech != null || sandFlyLegacySpeech != null || backTalkSpeech != null

    /** A plain-language account of where game speech will go, for the speech test and settings panel. */
    fun describeStatus(): String {
        val rateNote = if (useSystemTtsSettings) {
            "Using Android system TTS speed and voice."
        } else {
            val engineNote = ttsEnginePackage.ifBlank { "system default engine" }
            val voiceNote = ttsVoiceName.ifBlank { "default voice" }
            "Using custom VoxDeck TTS (${"%.2fx".format(speechRate)} speed, $engineNote, $voiceNote)."
        }
        val ttsPart = if (ttsReady && tts != null) {
            "An Android speech engine is ready. $rateNote"
        } else {
            "No Android speech engine is set up, so direct/fallback Android speech is unavailable."
        }
        val detectedReader = appContext?.let { detectActiveScreenReader(it) } ?: DetectedScreenReader.NONE
        val main = when {
            preferredBackend == PreferredBackend.ANDROID_TTS ->
                if (ttsReady && tts != null) {
                    "Game speech is set to use the Android speech engine directly."
                } else {
                    "Game speech is set to use the Android speech engine directly, but none is set up, so game speech will be silent."
                }
            sandFlySpeech != null || sandFlyLegacySpeech != null ->
                "Connected to SandFly. Game speech goes through SandFly."
            backTalkSpeech != null ->
                "Connected to Backtalk. If you don't hear game speech, open Backtalk's settings, " +
                    "turn on Let other apps speak, and allow VoxDeck in its Apps list. Backtalk also stays silent while locked."
            sandFlyBindAccepted || backTalkBindAccepted ->
                "Still connecting to the screen reader. Try testing again in a moment."
            detectedReader == DetectedScreenReader.TALKBACK ->
                "TalkBack is active. TalkBack does not provide a game-speech bridge, so VoxDeck falls back to Android TTS. " +
                    "For full screen-reader speech routing and direct touch gestures, use SandFly or BackTalk, or switch Play Pad mode to Accessible Buttons."
            else -> "Not connected to Backtalk or SandFly" + (lastBindProblem?.let { ": $it." } ?: ".")
        }
        return "$main $ttsPart"
    }

    @Synchronized
    fun reinitAndroidTts(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        ttsReady = false
        val previous = tts
        tts = null
        runCatching {
            previous?.stop()
            previous?.shutdown()
        }
        initAndroidTts(ctx)
    }

    private fun initAndroidTts(ctx: Context) {
        try {
            val targetEngine = if (!useSystemTtsSettings && ttsEnginePackage.isNotBlank()) {
                ttsEnginePackage
            } else {
                null
            }
            val listener = TextToSpeech.OnInitListener { status ->
                if (status == TextToSpeech.SUCCESS) {
                    lastAppliedTtsRate = Float.NaN
                    lastAppliedTtsPitch = Float.NaN
                    if (!useSystemTtsSettings) {
                        applyConfiguredVoice(tts)
                    }
                    ttsReady = true
                    Timber.i("[VoxDeckSpeech] Android TextToSpeech ready (useSystem=%b, engine=%s)", useSystemTtsSettings, targetEngine ?: "default")
                } else {
                    Timber.w("[VoxDeckSpeech] Android TextToSpeech init failed: status=%d", status)
                }
            }
            tts = if (targetEngine != null) {
                TextToSpeech(ctx, listener, targetEngine)
            } else {
                TextToSpeech(ctx, listener)
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckSpeech] Could not create Android TextToSpeech")
        }
    }

    private fun applyConfiguredVoice(engine: TextToSpeech?) {
        if (engine == null || ttsVoiceName.isBlank()) return
        runCatching {
            val match = engine.voices?.firstOrNull { it.name == ttsVoiceName }
            if (match != null) {
                engine.voice = match
            }
        }
    }

    private fun readSystemTtsRate(): Float {
        val ctx = appContext ?: return 1.0f
        return runCatching {
            Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.TTS_DEFAULT_RATE, 100) / 100f
        }.getOrDefault(1.0f).coerceIn(0.25f, 4.0f)
    }

    @Suppress("DEPRECATION")
    private fun readSystemTtsPitch(): Float {
        val ctx = appContext ?: return 1.0f
        return runCatching {
            Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.TTS_DEFAULT_PITCH, 100) / 100f
        }.getOrDefault(1.0f).coerceIn(0.25f, 4.0f)
    }

    fun activeBackend(): ActiveBackend = when {
        preferredBackend == PreferredBackend.ANDROID_TTS && ttsReady && tts != null -> ActiveBackend.ANDROID_TTS
        sandFlySpeech != null || sandFlyLegacySpeech != null -> ActiveBackend.SANDFLY
        backTalkSpeech != null -> ActiveBackend.BACKTALK
        ttsReady && tts != null -> ActiveBackend.ANDROID_TTS
        else -> ActiveBackend.NONE
    }

    fun isTtsReady(): Boolean = ttsReady && tts != null

    fun isImportantAnnouncementActive(): Boolean = importantAnnouncementActive

    fun lastSpoken(): String? = history.lastOrNull()

    fun recentHistory(): List<String> = history.toList()

    fun speak(
        text: String,
        interrupt: Boolean = false,
        rate: Float = 1.0f,
        pitch: Float = 1.0f,
        volume: Float = speechVolume,
        recordHistory: Boolean = true,
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (importantAnnouncementActive) return

        if (recordHistory) {
            history.add(cleaned)
            while (history.size > MAX_HISTORY) {
                history.removeAt(0)
            }
        }

        val relativeRate = rate.coerceIn(0.25f, 4.0f)
        val relativePitch = pitch.coerceIn(0.25f, 4.0f)
        val clampedVolume = volume.coerceIn(0.0f, 1.0f)

        // Direct Android TTS mode bypasses screen-reader rate limits for instant rapid scrolling.
        if (preferredBackend == PreferredBackend.ANDROID_TTS && speakViaAndroidTts(cleaned, interrupt, relativeRate, relativePitch)) {
            return
        }

        if (hasConnectedScreenReader()) {
            val srRate = (if (useSystemTtsSettings) relativeRate else speechRate * relativeRate).coerceIn(0.25f, 4.0f)
            val srPitch = (if (useSystemTtsSettings) relativePitch else speechPitch * relativePitch).coerceIn(0.25f, 4.0f)
            val utterance = SandFlySpeechCoalescer.PendingUtterance(
                text = cleaned,
                interrupt = interrupt,
                rate = srRate,
                pitch = srPitch,
                volume = clampedVolume,
            )
            when (val action = coalescer.submit(utterance, SystemClock.uptimeMillis())) {
                is SandFlySpeechCoalescer.Action.SpeakNow -> {
                    mainHandler.removeCallbacks(flushRunnable)
                    if (!deliverToScreenReader(action.utterance)) {
                        speakViaAndroidTts(cleaned, interrupt, relativeRate, relativePitch)
                    }
                }
                is SandFlySpeechCoalescer.Action.ScheduleFlush -> {
                    mainHandler.removeCallbacks(flushRunnable)
                    mainHandler.postDelayed(flushRunnable, action.delayMs)
                }
            }
            return
        }

        speakViaAndroidTts(cleaned, interrupt, relativeRate, relativePitch)
    }

    private fun performScheduledFlush() {
        when (val action = coalescer.flushIfReady(SystemClock.uptimeMillis())) {
            is SandFlySpeechCoalescer.Action.SpeakNow -> {
                if (!deliverToScreenReader(action.utterance)) {
                    speakViaAndroidTts(
                        action.utterance.text,
                        action.utterance.interrupt,
                        utteranceRelativeRate = 1.0f,
                        utteranceRelativePitch = 1.0f,
                    )
                }
            }
            is SandFlySpeechCoalescer.Action.ScheduleFlush -> {
                mainHandler.removeCallbacks(flushRunnable)
                mainHandler.postDelayed(flushRunnable, action.delayMs)
            }
            null -> Unit
        }
    }

    private fun deliverToScreenReader(u: SandFlySpeechCoalescer.PendingUtterance): Boolean {
        sandFlySpeech?.let { sf ->
            try {
                sf.speak(u.text, u.interrupt, u.rate, u.pitch, u.volume)
                return true
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] SandFly speak failed, falling back")
                sandFlySpeech = null
            }
        }

        sandFlyLegacySpeech?.let { sfLegacy ->
            try {
                sfLegacy.speak(u.text, u.interrupt, u.rate, u.pitch, u.volume)
                return true
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] SandFly legacy speak failed, falling back")
                sandFlyLegacySpeech = null
            }
        }

        backTalkSpeech?.let { bt ->
            try {
                bt.speak(u.text, u.interrupt, u.rate, u.pitch, u.volume)
                return true
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] BackTalk speak failed, falling back")
                backTalkSpeech = null
            }
        }

        return false
    }

    private fun speakViaAndroidTts(
        text: String,
        interrupt: Boolean,
        utteranceRelativeRate: Float,
        utteranceRelativePitch: Float,
    ): Boolean {
        val engine = tts
        if (ttsReady && engine != null) {
            return try {
                val effectiveRate = resolveEffectiveTtsRate(
                    useSystemTtsSettings = useSystemTtsSettings,
                    systemRate = readSystemTtsRate(),
                    customRate = speechRate,
                    utteranceRelativeRate = utteranceRelativeRate,
                )
                val effectivePitch = resolveEffectiveTtsPitch(
                    useSystemTtsSettings = useSystemTtsSettings,
                    systemPitch = readSystemTtsPitch(),
                    customPitch = speechPitch,
                    utteranceRelativePitch = utteranceRelativePitch,
                )
                if (lastAppliedTtsRate != effectiveRate) {
                    engine.setSpeechRate(effectiveRate)
                    lastAppliedTtsRate = effectiveRate
                }
                if (lastAppliedTtsPitch != effectivePitch) {
                    engine.setPitch(effectivePitch)
                    lastAppliedTtsPitch = effectivePitch
                }
                val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                engine.speak(text, queueMode, null, "vd_${System.nanoTime()}")
                true
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] Android TTS speak failed")
                false
            }
        }
        return false
    }

    fun announce(text: String) {
        speak(text = text, interrupt = true, recordHistory = false)
    }

    /**
     * Speaks an announcement that must not be interrupted, waits for an estimated speech duration,
     * and drops other VoxDeck speech while it is active. Callers should not navigate or change
     * screens until this returns.
     */
    suspend fun announceAndWait(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (activeBackend() == ActiveBackend.NONE) {
            withContext(Dispatchers.Main.immediate) { announce(cleaned) }
            return
        }
        val rate = when {
            !useSystemTtsSettings -> speechRate
            preferredBackend == PreferredBackend.ANDROID_TTS || !hasConnectedScreenReader() -> readSystemTtsRate()
            else -> 1.0f
        }
        importantAnnouncementActive = true
        try {
            withContext(Dispatchers.Main.immediate) {
                coalescer.clearPending()
                mainHandler.removeCallbacks(flushRunnable)
                speakImportantNow(cleaned)
            }
            delay(estimateAnnouncementDurationMs(cleaned, rate))
        } finally {
            importantAnnouncementActive = false
        }
    }

    private fun speakImportantNow(cleaned: String) {
        if (preferredBackend == PreferredBackend.ANDROID_TTS && speakViaAndroidTts(cleaned, true, 1.0f, 1.0f)) {
            return
        }
        if (hasConnectedScreenReader()) {
            val srRate = (if (useSystemTtsSettings) 1.0f else speechRate).coerceIn(0.25f, 4.0f)
            val srPitch = (if (useSystemTtsSettings) 1.0f else speechPitch).coerceIn(0.25f, 4.0f)
            val utterance = SandFlySpeechCoalescer.PendingUtterance(
                text = cleaned,
                interrupt = true,
                rate = srRate,
                pitch = srPitch,
                volume = speechVolume.coerceIn(0.0f, 1.0f),
            )
            if (deliverToScreenReader(utterance)) return
        }
        speakViaAndroidTts(cleaned, true, 1.0f, 1.0f)
    }

    fun repeatLast() {
        val last = lastSpoken()
        if (last != null) {
            if (importantAnnouncementActive) return
            speak(text = last, interrupt = true, recordHistory = false)
        } else {
            announce("No recent game speech")
        }
    }

    fun stop() {
        coalescer.clearPending()
        mainHandler.removeCallbacks(flushRunnable)

        if (preferredBackend == PreferredBackend.ANDROID_TTS) {
            if (ttsReady) {
                try {
                    tts?.stop()
                } catch (e: Exception) {
                    Timber.w(e, "[VoxDeckSpeech] Android TTS stop failed")
                }
            }
            return
        }

        sandFlySpeech?.let { sf ->
            try {
                sf.stop()
                return
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] SandFly stop failed")
                sandFlySpeech = null
            }
        }
        sandFlyLegacySpeech?.let { sfLegacy ->
            try {
                sfLegacy.stop()
                return
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] SandFly legacy stop failed")
                sandFlyLegacySpeech = null
            }
        }
        backTalkSpeech?.let { bt ->
            try {
                bt.stop()
                return
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] BackTalk stop failed")
                backTalkSpeech = null
            }
        }
        if (ttsReady) {
            try {
                tts?.stop()
            } catch (e: Exception) {
                Timber.w(e, "[VoxDeckSpeech] Android TTS stop failed")
            }
        }
    }
}

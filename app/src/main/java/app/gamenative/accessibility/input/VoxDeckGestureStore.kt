package app.gamenative.accessibility.input

import android.content.Context
import app.gamenative.accessibility.ui.VoxDeckGameControlsCatalog
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Atomic JSON store at filesDir/VoxDeck/gesture-profiles.json for global and per-game
 * gesture profiles, built-in preset toggles, and JSON backup import/export.
 */
object VoxDeckGestureStore {

    private const val STORE_REL_PATH = "VoxDeck/gesture-profiles.json"

    private val lock = Any()
    private val _configFlow = MutableStateFlow(VoxDeckGestureConfig())
    val configFlow: StateFlow<VoxDeckGestureConfig> = _configFlow.asStateFlow()

    val currentConfig: VoxDeckGestureConfig
        get() = _configFlow.value

    @Volatile
    private var initialized: Boolean = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = storageFile(context.applicationContext)
            if (file.isFile) {
                runCatching {
                    val loaded = VoxDeckGestureConfigCodec.fromJson(file.readText(Charsets.UTF_8))
                    _configFlow.value = loaded
                }.onFailure { err ->
                    Timber.w(err, "[VoxDeckGestures] Failed to load %s; using defaults", file.absolutePath)
                }
            }
            initialized = true
        }
    }

    fun canonicalGameKey(
        gameId: String?,
        gameName: String? = null,
        installLocation: String? = null,
    ): String? = VoxDeckGameControlsCatalog.canonicalId(
        gameId = gameId,
        gameName = gameName,
        installLocation = installLocation,
    )

    fun resolve(
        gameId: String?,
        gameName: String? = null,
        installLocation: String? = null,
    ): ResolvedGestureProfile {
        val key = canonicalGameKey(gameId, gameName, installLocation)
        return VoxDeckBuiltInGesturePresets.resolve(_configFlow.value, key)
    }

    fun saveGlobalProfile(context: Context, profile: VoxDeckGestureProfile) {
        init(context)
        updateAndPersist(context) { current ->
            current.copy(globalProfile = profile)
        }
    }

    fun saveGameProfile(context: Context, gameKey: String, profile: VoxDeckGestureProfile) {
        init(context)
        val normalized = gameKey.trim().lowercase()
        if (normalized.isEmpty()) return
        updateAndPersist(context) { current ->
            val updated = current.perGameProfiles.toMutableMap()
            updated[normalized] = profile
            current.copy(perGameProfiles = updated)
        }
    }

    fun resetGameProfile(context: Context, gameKey: String) {
        init(context)
        val normalized = gameKey.trim().lowercase()
        if (normalized.isEmpty()) return
        updateAndPersist(context) { current ->
            val updated = current.perGameProfiles.toMutableMap()
            updated.remove(normalized)
            current.copy(perGameProfiles = updated)
        }
    }

    fun resetGlobalProfile(context: Context) {
        init(context)
        updateAndPersist(context) { current ->
            current.copy(globalProfile = VoxDeckGestureProfile())
        }
    }

    fun resetAll(context: Context) {
        init(context)
        updateAndPersist(context) {
            VoxDeckGestureConfig()
        }
    }

    fun setUseBuiltInPresets(context: Context, enabled: Boolean) {
        init(context)
        updateAndPersist(context) { current ->
            current.copy(useBuiltInGamePresets = enabled)
        }
    }

    fun exportJson(): String = VoxDeckGestureConfigCodec.toJson(_configFlow.value)

    fun importJson(context: Context, raw: String): Result<Int> {
        init(context)
        return runCatching {
            val parsed = VoxDeckGestureConfigCodec.fromJson(raw)
            synchronized(lock) {
                _configFlow.value = parsed
                writeAtomically(storageFile(context.applicationContext), parsed)
            }
            parsed.perGameProfiles.size
        }
    }

    private fun updateAndPersist(
        context: Context,
        transform: (VoxDeckGestureConfig) -> VoxDeckGestureConfig,
    ) {
        val ctx = context.applicationContext
        synchronized(lock) {
            val next = transform(_configFlow.value)
            _configFlow.value = next
            writeAtomically(storageFile(ctx), next)
        }
    }

    private fun storageFile(context: Context): File =
        File(context.filesDir, STORE_REL_PATH)

    private fun writeAtomically(file: File, config: VoxDeckGestureConfig) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(VoxDeckGestureConfigCodec.toJson(config), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            Timber.w(e, "[VoxDeckGestures] Failed to persist gesture profiles")
        }
    }
}

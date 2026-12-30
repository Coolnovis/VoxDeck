package app.gamenative.ui.screen.xserver

import app.gamenative.ui.screen.support.WineRegistryText
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Keeps Wine's `Software\Wine\Drivers\Audio` value in `user.reg` equal to the audio driver the
 * container asks for. The registry value is the source of truth: `extraData.audioDriver` is only
 * a legacy cache and can disagree with the container's top-level `audioDriver` after a hand edit.
 */
internal object WineAudioDriver {
    const val REGISTRY_KEY = "Software\\Wine\\Drivers"
    const val REGISTRY_VALUE = "Audio"

    fun registryValue(audioDriver: String): String? = when (audioDriver) {
        "alsa" -> "alsa"
        "pulseaudio" -> "pulse"
        "disabled" -> ""
        else -> null
    }

    /**
     * Writes the Wine audio driver value when the current registry value differs. Returns true
     * when the file was changed. An unknown audio driver is left alone.
     */
    fun syncRegistry(userReg: File, audioDriver: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val desired = registryValue(audioDriver) ?: return false
        val text = if (userReg.isFile) userReg.readText(Charsets.ISO_8859_1) else ""
        val current = WineRegistryText.read(text, REGISTRY_KEY, listOf(REGISTRY_VALUE))[REGISTRY_VALUE]
        val desiredRaw = WineRegistryText.encodeValue("string", desired)
        if (current != null && WineRegistryText.canonical(current) == WineRegistryText.canonical(desiredRaw)) {
            return false
        }
        val merged = WineRegistryText.merge(
            text,
            REGISTRY_KEY,
            listOf(WineRegistryText.Change(REGISTRY_VALUE, desiredRaw)),
            nowMillis,
        )
        writeAtomically(userReg, merged.text.toByteArray(Charsets.ISO_8859_1))
        return true
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.voxdeck.tmp")
        try {
            tmp.writeBytes(bytes)
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.delete()
        }
    }
}

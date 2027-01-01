package app.gamenative.utils

import android.content.Context
import android.system.Os
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Replaces Proton 11.0-2 ARM64ec's vulnerable aarch64-unix crypt32 library with the
 * rebuilt file from [ASSET_PATH]. The replacement is gated on the exact vulnerable
 * SHA-256 so other Proton versions and unknown files are left untouched.
 *
 * The bug: crypt32 closed a certificate file descriptor with fclose() and then closed
 * the same number again, which could close another thread's reused FILE* descriptor
 * and make Android fdsan abort the process. See tools/proton/README.md.
 */
object ProtonCrypt32Fix {
    const val ASSET_PATH = "proton/crypt32.so"
    const val TARGET_RELATIVE_PATH = "lib/wine/aarch64-unix/crypt32.so"
    const val VULNERABLE_SHA256 = "808f06d3296c8fb121960a406ff8d3f86ade4186d4d5c2d45d4b97f5c75878ba"
    const val FIXED_SHA256 = "05a9b64b2e87cc31a69a23d7976c9bd2d4b6c5c0b90c216912875404373842f8"
    private const val REPLACEMENT_MODE = 493 // 0755

    @JvmStatic
    fun applyIfNeeded(context: Context, winePath: String?) {
        if (winePath.isNullOrBlank()) return
        val target = File(winePath, TARGET_RELATIVE_PATH)
        if (!target.isFile) return

        val current = try {
            sha256(target)
        } catch (t: Throwable) {
            Timber.w(t, "ProtonCrypt32Fix: cannot hash %s", target)
            return
        }
        if (current == FIXED_SHA256) return
        if (!needsReplacement(current)) {
            Timber.i("ProtonCrypt32Fix: leaving unknown crypt32.so (%s) at %s", current, target)
            return
        }

        val tmp = File(target.parentFile, "crypt32.so.voxdeck-fix.tmp")
        try {
            context.assets.open(ASSET_PATH).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            val replacementHash = sha256(tmp)
            if (replacementHash != FIXED_SHA256) {
                tmp.delete()
                Timber.e("ProtonCrypt32Fix: bundled crypt32.so hash mismatch: %s", replacementHash)
                return
            }
            Os.chmod(tmp.absolutePath, REPLACEMENT_MODE)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                Timber.e("ProtonCrypt32Fix: could not replace %s", target)
                return
            }
            Timber.i("ProtonCrypt32Fix: replaced vulnerable crypt32.so at %s", target)
        } catch (t: Throwable) {
            tmp.delete()
            Timber.e(t, "ProtonCrypt32Fix: failed to replace %s", target)
        }
    }

    internal fun needsReplacement(currentSha256: String): Boolean = currentSha256 == VULNERABLE_SHA256

    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

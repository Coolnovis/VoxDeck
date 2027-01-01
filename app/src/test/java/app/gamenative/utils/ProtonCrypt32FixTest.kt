package app.gamenative.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProtonCrypt32FixTest {
    @Test
    fun `bundled crypt32 asset matches the fixed hash`() {
        val candidates = listOf(
            File("src/main/assets/proton/crypt32.so"),
            File("app/src/main/assets/proton/crypt32.so"),
        )
        val asset = candidates.firstOrNull { it.isFile }
            ?: error("bundled proton/crypt32.so not found from ${File(".").absolutePath}")
        assertEquals(ProtonCrypt32Fix.FIXED_SHA256, ProtonCrypt32Fix.sha256(asset))
        assertFalse(ProtonCrypt32Fix.needsReplacement(ProtonCrypt32Fix.FIXED_SHA256))
    }

    @Test
    fun `only the vulnerable crypt32 hash is replaced`() {
        assertTrue(ProtonCrypt32Fix.needsReplacement(ProtonCrypt32Fix.VULNERABLE_SHA256))
        assertFalse(ProtonCrypt32Fix.needsReplacement(ProtonCrypt32Fix.FIXED_SHA256))
        assertFalse(ProtonCrypt32Fix.needsReplacement(""))
        assertFalse(ProtonCrypt32Fix.needsReplacement("0".repeat(64)))
    }
}

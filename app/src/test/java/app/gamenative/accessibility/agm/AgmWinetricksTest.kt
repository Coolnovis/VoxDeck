package app.gamenative.accessibility.agm

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgmWinetricksTest {

    private fun recipe(winetricks: List<String>, id: String = "test-game") = AudiogameRecipe(
        id = id,
        name = "Test Game",
        installType = "zip",
        downloads = listOf("https://example.com/game.zip"),
        launcherExe = "game.exe",
        silentArgs = "",
        winVer = "win10",
        wineArch = "win64",
        winetricks = winetricks,
        usesSapi = false,
        usesTolkOrNvda = false,
        notes = "",
    )

    private fun tempPrefix(): File = Files.createTempDirectory("agm-prefix").toFile()

    // --------------------------------------------------------------
    // Recipe parsing
    // --------------------------------------------------------------

    @Test
    fun `a heros call recipe yields its four runtimes and win7 in order`() {
        val plan = AgmWinetricks.plan(
            recipe(listOf("speechsdk", "corefonts", "dotnet462", "xna40", "win7"), id = "a-hero-s-call"),
        )
        assertEquals(
            listOf("speechsdk", "corefonts", "dotnet462", "xna40", "win7"),
            plan.toApply.map { it.name },
        )
        assertTrue(plan.unsupported.isEmpty())
        assertTrue(plan.providedByBridge.isEmpty())
    }

    @Test
    fun `tokenized shell commands are not verbs`() {
        // The Bokurano Daibouken 3 recipe: a tokenized 7z command, no verbs.
        val bk3 = recipe(
            listOf(
                "install_with_progress", "7z", "Extracting", "game", "files...",
                "x", "-o\"\$WINEPREFIX/drive_c/nyanchangame/bk3",
            ),
        )
        assertTrue(AgmWinetricks.plan(bk3).isEmpty)
        // Installer recipes whose list is a tokenized wine invocation.
        val bg = recipe(listOf("wine", "setup.exe", "/silent"))
        assertTrue(AgmWinetricks.plan(bg).isEmpty)
    }

    @Test
    fun `verbs are found inside a tokenized winetricks invocation`() {
        // Dreamland's list is the literal command AGM ran on Linux.
        val plan = AgmWinetricks.plan(
            recipe(listOf("to", "~/.local/wine64", "winetricks", "-q", "vcrun2019", "d3dcompiler_47")),
        )
        assertEquals(listOf("vcrun2019", "d3dcompiler_47"), plan.toApply.map { it.name })
        // Tactical Battle: environment assignments around the same shape.
        val tb = AgmWinetricks.plan(recipe(listOf("LC_ALL=C", "DISPLAY=", "winetricks", "-q", "dotnet462")))
        assertEquals(listOf("dotnet462"), tb.toApply.map { it.name })
    }

    @Test
    fun `duplicate verbs collapse and order is kept`() {
        val plan = AgmWinetricks.plan(recipe(listOf("quartz", "vb6run", "quartz", "dx8vb")))
        assertEquals(listOf("quartz", "vb6run", "dx8vb"), plan.toApply.map { it.name })
    }

    @Test
    fun `sapi is provided by the speech bridge, not installed`() {
        val plan = AgmWinetricks.plan(recipe(listOf("sapi", "vb6run", "dx8vb", "quartz")))
        assertEquals(listOf("vb6run", "dx8vb", "quartz"), plan.toApply.map { it.name })
        assertEquals(listOf("sapi"), plan.providedByBridge.map { it.name })
    }

    @Test
    fun `unsupported verbs are reported, not dropped`() {
        val plan = AgmWinetricks.plan(recipe(listOf("speechsdk", "wmp11", "mf", "dotnet40")))
        assertEquals(listOf("speechsdk", "dotnet40"), plan.toApply.map { it.name })
        assertEquals(listOf("wmp11", "mf"), plan.unsupported.map { it.first })
    }

    @Test
    fun `directmusic expands to its family`() {
        val plan = AgmWinetricks.plan(recipe(listOf("directmusic")))
        val names = plan.toApply.map { it.name }
        assertTrue("directmusic" in names)
        for (member in listOf("dmband", "dmcompos", "dmime", "dmloader", "dmscript", "dmstyle", "dmsynth", "dmusic", "dmusic32", "dsound", "dswave")) {
            assertTrue("$member missing from directmusic expansion", member in names)
        }
    }

    @Test
    fun `every catalog verb token resolves to a classification`() {
        // One representative sweep over the shapes the real catalog uses.
        val shapes = listOf(
            listOf("vb6run", "dx8vb", "quartz"),
            listOf("vb6run", "mfc42"),
            listOf("sapi", "vcrun2008", "gdiplus", "xact", "dotnet48", "xna40"),
            listOf("speechsdk", "msvcrt40", "gdiplus", "wmp11", "mf", "dotnet40", "xna40", "win7"),
            listOf("dsound", "directmusic"),
            listOf("directplay"),
            listOf("dotnet462"),
        )
        for (shape in shapes) {
            val plan = AgmWinetricks.plan(recipe(shape))
            val classifiedNames = plan.toApply.map { it.name } +
                plan.providedByBridge.map { it.name } +
                plan.unsupported.map { it.first }
            for (token in shape) {
                assertTrue("token $token unclassified in $shape", token in classifiedNames)
            }
        }
    }

    // --------------------------------------------------------------
    // Verb definitions
    // --------------------------------------------------------------

    @Test
    fun `dotnet462 removes mono and sets win7 before running its installer`() {
        val verb = AgmWinetricks.VERBS.getValue("dotnet462")
        assertEquals(AgmWinetricks.Step.RemoveMono, verb.steps[0])
        assertEquals(AgmWinetricks.Step.SetWinver("win7"), verb.steps[1])
        val guest = verb.steps.filterIsInstance<AgmWinetricks.Step.Guest>().single()
        assertTrue(guest.command.contains("NDP462-KB3151800"))
        assertEquals("WINEDLLOVERRIDES=fusion=b", guest.envPrefix)
        assertTrue(guest.wineserverWait)
    }

    @Test
    fun `corefonts fetches eleven packages and registers every font`() {
        val verb = AgmWinetricks.VERBS.getValue("corefonts")
        val fetches = verb.steps.filterIsInstance<AgmWinetricks.Step.Fetch>()
        assertEquals(11, fetches.size)
        assertTrue(fetches.all { it.download.cacheKey == "corefonts" })
        val registrations = verb.steps.filterIsInstance<AgmWinetricks.Step.Reg>()
        // 30 fonts, two registry keys each (NT and 9x paths, as winetricks writes both).
        assertEquals(60, registrations.size)
        assertTrue(verb.steps.last() is AgmWinetricks.Step.TouchPrefixFile)
    }

    @Test
    fun `shared payloads are only counted once for the download warning`() {
        val plan = AgmWinetricks.plan(recipe(listOf("quartz", "gdiplus")))
        val both = plan.downloadBytes(plan.toApply)
        val quartzOnly = plan.downloadBytes(listOf(AgmWinetricks.VERBS.getValue("quartz")))
        assertEquals(quartzOnly, both)
        assertTrue(both > 1_400_000_000L) // the two Win7 SP1 packages
    }

    @Test
    fun `all payload hashes are well formed`() {
        val downloads = AgmWinetricks.VERBS.values
            .flatMap { it.steps }
            .filterIsInstance<AgmWinetricks.Step.Fetch>()
            .map { it.download }
            .distinct()
        assertTrue(downloads.size >= 20)
        for (download in downloads) {
            assertTrue("${download.fileName} hash", download.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue("${download.fileName} urls", download.urls.isNotEmpty())
        }
    }

    // --------------------------------------------------------------
    // Stamp
    // --------------------------------------------------------------

    @Test
    fun `stamp survives a serialize parse round trip`() {
        val stamp = AgmWinetricks.Stamp(
            mapOf(
                "vb6run" to AgmWinetricks.StampEntry(
                    1735123456789L,
                    mapOf("drive_c/windows/syswow64/msvbvm60.dll" to "b18870f6"),
                ),
                "xna40" to AgmWinetricks.StampEntry(1735123456790L, emptyMap()),
            ),
        )
        val parsed = AgmWinetricks.Stamp.parse(stamp.serialize())
        assertEquals(stamp.entries, parsed.entries)
    }

    @Test
    fun `stamp read of a prefix without one is empty`() {
        val stamp = AgmWinetricks.Stamp.read(tempPrefix())
        assertTrue(stamp.entries.isEmpty())
    }

    // --------------------------------------------------------------
    // Probes
    // --------------------------------------------------------------

    @Test
    fun `stamped files probe follows the files on disk`() {
        val prefix = tempPrefix()
        val dll = File(prefix, "drive_c/windows/syswow64/msvbvm60.dll")
        dll.parentFile.mkdirs()
        dll.writeBytes(byteArrayOf(1, 2, 3, 4))
        val verb = AgmWinetricks.VERBS.getValue("vb6run")
        val stamp = AgmWinetricks.Stamp(
            mapOf("vb6run" to AgmWinetricks.StampEntry(1L, mapOf("drive_c/windows/syswow64/msvbvm60.dll" to AgmWinetricks.sha256Hex(dll)))),
        )
        assertTrue(AgmWinetricks.isApplied(verb, prefix, stamp))

        // Same stamp, tampered file: no longer applied.
        dll.writeBytes(byteArrayOf(9, 9, 9))
        assertFalse(AgmWinetricks.isApplied(verb, prefix, stamp))

        // File intact but no stamp entry: not applied (the stamp is the record).
        assertFalse(AgmWinetricks.isApplied(verb, prefix, AgmWinetricks.Stamp(emptyMap())))
    }

    @Test
    fun `registry text probe accepts preinstalled products without a stamp`() {
        val prefix = tempPrefix()
        File(prefix, "system.reg").writeText(
            "[Software\\\\Microsoft\\\\Windows\\\\CurrentVersion\\\\Uninstall\\\\XNA]\n\"DisplayName\"=\"Microsoft XNA Framework Redistributable 4.0\"\n",
        )
        val verb = AgmWinetricks.VERBS.getValue("xna40")
        assertFalse(verb.stampRequired)
        assertTrue(AgmWinetricks.isApplied(verb, prefix, AgmWinetricks.Stamp(emptyMap())))
    }

    @Test
    fun `winver probe reads the current version out of system reg`() {
        val prefix = tempPrefix()
        File(prefix, "system.reg").writeText(
            "[Software\\\\Microsoft\\\\Windows NT\\\\CurrentVersion] 1735\n\"CurrentVersion\"=\"6.1\"\n\"ProductName\"=\"Microsoft Windows 7\"\n",
        )
        assertEquals("6.1", AgmWinetricks.currentVersionValue(prefix))
        val win7 = AgmWinetricks.VERBS.getValue("win7")
        assertTrue(AgmWinetricks.isApplied(win7, prefix, AgmWinetricks.Stamp(emptyMap())))
        val win10 = AgmWinetricks.VERBS.getValue("win10")
        assertFalse(AgmWinetricks.isApplied(win10, prefix, AgmWinetricks.Stamp(emptyMap())))
    }

    @Test
    fun `dotnet probe needs the stamp even when mscorlib exists`() {
        // Wine Mono also ships an mscorlib; on its own it must not satisfy
        // the dotnet462 probe.
        val prefix = tempPrefix()
        val mscorlib = File(prefix, "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll")
        mscorlib.parentFile.mkdirs()
        mscorlib.writeBytes(byteArrayOf(1))
        val verb = AgmWinetricks.VERBS.getValue("dotnet462")
        assertFalse(AgmWinetricks.isApplied(verb, prefix, AgmWinetricks.Stamp(emptyMap())))
        val stamp = AgmWinetricks.Stamp(mapOf("dotnet462" to AgmWinetricks.StampEntry(1L, emptyMap())))
        assertTrue(AgmWinetricks.isApplied(verb, prefix, stamp))
    }

    // --------------------------------------------------------------
    // .reg rendering
    // --------------------------------------------------------------

    @Test
    fun `reg file renders overrides dwords and key deletions`() {
        val text = AgmWinetricks.renderRegFile(
            listOf(
                AgmWinetricks.RegWrite("HKEY_CURRENT_USER\\Software\\Wine\\DllOverrides", "quartz", AgmWinetricks.RegType.SZ, "native,builtin"),
                AgmWinetricks.RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Install", AgmWinetricks.RegType.DWORD, "1"),
                AgmWinetricks.RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v3.5", null, deleteKey = true),
            ),
        )
        assertTrue(text.startsWith("Windows Registry Editor Version 5.00"))
        assertTrue(text.contains("[HKEY_CURRENT_USER\\Software\\Wine\\DllOverrides]"))
        assertTrue(text.contains("\"quartz\"=\"native,builtin\""))
        assertTrue(text.contains("\"Install\"=dword:00000001"))
        assertTrue(text.contains("[-HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v3.5]"))
    }

    @Test
    fun `dll override helper targets the wine overrides key`() {
        val step = AgmWinetricks.dllOverride("sapi", "native") as AgmWinetricks.Step.Reg
        assertEquals("HKEY_CURRENT_USER\\Software\\Wine\\DllOverrides", step.write.key)
        assertEquals("sapi", step.write.valueName)
        assertEquals("native", step.write.data)
    }

    // --------------------------------------------------------------
    // Helpers
    // --------------------------------------------------------------

    @Test
    fun `glob matching is case insensitive`() {
        assertTrue(AgmWinetricks.nameMatchesGlob("AndaleMo.TTF", "*.ttf"))
        assertTrue(AgmWinetricks.nameMatchesGlob("mfc42u.dll", "mfc42*.dll"))
        assertTrue(AgmWinetricks.nameMatchesGlob("Jun2010_XACT_x86.cab", "*_x86.cab"))
        assertFalse(AgmWinetricks.nameMatchesGlob("xactengine3_7.dll", "*.cab"))
    }

    @Test
    fun `sha256 of a known file`() {
        val file = File(tempPrefix(), "abc.bin")
        file.writeBytes("abc".toByteArray())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AgmWinetricks.sha256Hex(file),
        )
    }

    @Test
    fun `embedded cabinet scan picks the largest cabinet that fits`() {
        val bytes = ByteArray(4096)
        // A small decoy cabinet at 100, declared length 200.
        writeCabinetHeader(bytes, 100, 200)
        // The real one at 1000, declared length 3000.
        writeCabinetHeader(bytes, 1000, 3000)
        // A lying header at 3500 claiming more than the file holds.
        writeCabinetHeader(bytes, 3500, 99999)
        assertEquals(1000 to 3000, AgmWinetricks.findEmbeddedCabinet(bytes))
        assertEquals(null, AgmWinetricks.findEmbeddedCabinet(ByteArray(64)))
    }

    private fun writeCabinetHeader(bytes: ByteArray, offset: Int, length: Int) {
        bytes[offset] = 'M'.code.toByte()
        bytes[offset + 1] = 'S'.code.toByte()
        bytes[offset + 2] = 'C'.code.toByte()
        bytes[offset + 3] = 'F'.code.toByte()
        bytes[offset + 8] = (length and 0xFF).toByte()
        bytes[offset + 9] = ((length shr 8) and 0xFF).toByte()
        bytes[offset + 10] = ((length shr 16) and 0xFF).toByte()
        bytes[offset + 11] = ((length shr 24) and 0xFF).toByte()
    }
}

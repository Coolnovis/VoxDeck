package app.gamenative.accessibility.agm

import java.io.File
import java.security.MessageDigest

/**
 * The winetricks verbs an Audiogame Manager recipe can ask for, and what
 * VoxDeck does about each of them.
 *
 * Upstream audiogame-manager runs real winetricks into its Wine prefix at
 * install time. VoxDeck's installer never did: it read the recipe's
 * `winetricks` list only to spot 7-Zip unpack commands (see
 * [AudiogameInstaller.sevenZExtractionTarget]), so a game whose recipe names
 * actual runtimes — A Hero's Call's `dotnet462`, `xna40`, `speechsdk`,
 * `corefonts` — landed in a prefix without them and died seconds after its
 * window appeared (Galaxy S25+, 2026-12-25). The verbs are applied at first
 * launch instead, by [AgmRuntimeInstaller], the one place a guest executor
 * exists; this file is the Android-free half: the verb catalog, the recipe
 * parser, the applied-state stamp, and the probes that decide whether a verb
 * is really in the prefix.
 *
 * Honesty rules, mirroring winetricks itself:
 *  - Every payload is downloaded from the URL winetricks uses and verified
 *    against the SHA-256 winetricks records for it before anything runs.
 *  - A verb counts as applied only when its probe passes in the prefix —
 *    never merely because its installer was started.
 *  - Verbs VoxDeck cannot apply are reported as unsupported, never silently
 *    skipped; recipe tokens that are not verbs at all (most of the catalog's
 *    lists are tokenized shell commands: `wine`, `7z`, `-o...`, paths) are
 *    ignored by design, exactly as before.
 */
object AgmWinetricks {

    const val SYSWOW64 = "drive_c/windows/syswow64"
    const val SYSTEM32 = "drive_c/windows/system32"
    const val FONTS_DIR = "drive_c/windows/Fonts"
    const val STAGING_DIR = "drive_c/voxdeck-runtimes"
    const val STAMP_FILE = ".voxdeck-winetricks"

    // ------------------------------------------------------------------
    // Payloads: the exact downloads winetricks performs, with its hashes.
    // ------------------------------------------------------------------

    data class Download(
        val cacheKey: String,
        val fileName: String,
        val urls: List<String>,
        val sha256: String,
        /** Approximate size, only used to warn the player before a big first-launch download. */
        val approxBytes: Long = 0,
    )

    private fun dl(cacheKey: String, fileName: String, sha256: String, approxBytes: Long = 0, vararg urls: String) =
        Download(cacheKey, fileName, urls.toList(), sha256, approxBytes)

    val XPSP3 = dl(
        "winxpsp3", "WindowsXP-KB936929-SP3-x86-ENU.exe",
        "62e524a552db9f6fd22d469010ea4d7e28ee06fa615a1c34362129f808916654", 331_805_736,
        "http://www.download.windowsupdate.com/msdownload/update/software/dflt/2008/04/windowsxp-kb936929-sp3-x86-enu_c81472f7eeea2eca421e116cd4c03e2300ebfde4.exe",
    )
    val WIN7SP1_X86 = dl(
        "win7sp1", "windows6.1-KB976932-X86.exe",
        "e5449839955a22fc4dd596291aff1433b998f9797e1c784232226aba1f8abd97", 563_934_504,
        "http://download.windowsupdate.com/msdownload/update/software/svpk/2011/02/windows6.1-kb976932-x86_c3516bc5c9e69fee6d9ac4f981f5b95977a8a2fa.exe",
    )
    val WIN7SP1_X64 = dl(
        "win7sp1", "windows6.1-KB976932-X64.exe",
        "f4d1d418d91b1619688a482680ee032ffd2b65e420c6d2eaecf8aa3762aa64c8", 947_070_088,
        "http://download.windowsupdate.com/msdownload/update/software/svpk/2011/02/windows6.1-kb976932-x64_74865ef2562006e51d7f9333b4a8d45b7a749dab.exe",
    )
    val DX8VB = dl(
        "dx8vb", "DX81NTger.exe",
        "31513966a29dc100165072891d21b5c5e0dd2632abf3409a843cefb3a9886f13", 7_837_320,
        "https://download.microsoft.com/download/win2000pro/dx/8.1/NT5/DE/DX81NTger.exe",
    )
    val VC6REDIST = dl(
        "vcrun6", "VC6RedistSetup_deu.exe",
        "c2eb91d9c4448d50e46a32fecbcc3b418706d002beab9b5f4981de552098cee7", 0,
        "https://download.microsoft.com/download/vc60pro/Update/2/W9XNT4/EN-US/VC6RedistSetup_deu.exe",
    )
    val XNA40 = dl(
        "xna40", "xnafx40_redist.msi",
        "e6c41d692ebcba854dad4b1c52bb7ddd05926bad3105595d6596b8bab01c25e7", 6_000_000,
        "https://web.archive.org/web/20120325002813/https://download.microsoft.com/download/A/C/2/AC2C903B-E6E8-42C2-9FD7-BEBAC362A930/xnafx40_redist.msi",
    )
    val SPEECHSDK = dl(
        "speechsdk", "SpeechSDK51.exe",
        "520aa5d1a72dc6f41dc9b8b88603228ffd5d5d6f696224fc237ec4828fe7f6e0", 71_275_856,
        "https://web.archive.org/web/20110805062427/https://download.microsoft.com/download/B/4/3/B4314928-7B71-4336-9DE7-6FA4CF00B7B3/SpeechSDK51.exe",
    )
    val DOTNET462 = dl(
        "dotnet462", "NDP462-KB3151800-x86-x64-AllOS-ENU.exe",
        "b4cbb4bc9a3983ec3be9f80447e0d619d15256a9ce66ff414ae6e3856705e237", 59_000_000,
        "https://download.visualstudio.microsoft.com/download/pr/8e396c75-4d0d-41d3-aea8-848babc2736a/80b431456d8866ebe053eb8b81a168b3/NDP462-KB3151800-x86-x64-AllOS-ENU.exe",
    )
    val DOTNET40 = dl(
        "dotnet40", "dotNetFx40_Full_x86_x64.exe",
        "65e064258f2e418816b304f646ff9e87af101e4c9552ab064bb74d281c38659f", 50_000_000,
        "https://download.microsoft.com/download/9/5/A/95A9616B-7A37-4AF6-BC36-D6EA96C8DAAE/dotNetFx40_Full_x86_x64.exe",
    )
    val DOTNET48 = dl(
        "dotnet48", "ndp48-x86-x64-allos-enu.exe",
        "95889d6de3f2070c07790ad6cf2000d33d9a1bdfc6a381725ab82ab1c314fd53", 72_000_000,
        "https://download.visualstudio.microsoft.com/download/pr/7afca223-55d2-470a-8edc-6a1739ae3252/abd170b4b0ec15ad0222a809b761a036/ndp48-x86-x64-allos-enu.exe",
    )
    val VCRUN2008_X86 = dl(
        "vcrun2008", "vcredist_x86.exe",
        "8742bcbf24ef328a72d2a27b693cc7071e38d3bb4b9b44dec42aa3d2c8d61d92", 0,
        "https://download.microsoft.com/download/5/D/8/5D8C65CB-C849-4025-8E95-C3966CAFD8AE/vcredist_x86.exe",
    )
    val VCRUN2008_X64 = dl(
        "vcrun2008", "vcredist_x64.exe",
        "c5e273a4a16ab4d5471e91c7477719a2f45ddadb76c7f98a38fa5074a6838654", 0,
        "https://download.microsoft.com/download/5/D/8/5D8C65CB-C849-4025-8E95-C3966CAFD8AE/vcredist_x64.exe",
    )
    // aka.ms serves the current VS2019 redistributable build; the hashes are
    // the ones winetricks records for it (2026-08-26). If Microsoft rotates
    // the build, verification fails loudly and the verb is reported failed —
    // an unverified payload is never installed.
    val VCRUN2019_X86 = dl(
        "vcrun2019", "vc_redist.x86.exe",
        "38c9437e6e9ef1db2671b3f0c879febec08521bd2c23231199f626b69ae1c65e", 14_000_000,
        "https://aka.ms/vs/16/release/vc_redist.x86.exe",
    )
    val VCRUN2019_X64 = dl(
        "vcrun2019", "vc_redist.x64.exe",
        "6afae68a783f11292149175844aed0e2ce3f247bc0250f6cb18c931295b3f399", 25_000_000,
        "https://aka.ms/vs/16/release/vc_redist.x64.exe",
    )
    val DX_FEB2010 = dl(
        "directx9", "directx_feb2010_redist.exe",
        "f6d191e89a963d7cca34f169d30f49eab99c1ed3bb92da73ec43617caaa1e93f", 109_072_752,
        "https://web.archive.org/web/20100205000000id_/https://download.microsoft.com/download/E/E/1/EE17FF74-6C45-4575-9CF4-7FC2597ACD18/directx_feb2010_redist.exe",
        "https://files.holarse-linuxgaming.de/mirrors/microsoft/directx_feb2010_redist.exe",
    )
    val DX_JUN2010 = dl(
        "directx9", "directx_Jun2010_redist.exe",
        "053f76dcbb28802e23341b6a787e3b0791c0fa5c8d4d011b1044172dbf89c73b", 100_275_120,
        "https://download.microsoft.com/download/8/4/A/84A35BF1-DAFE-4AE8-82AF-AD2AE20B6B14/directx_Jun2010_redist.exe",
    )
    val DX_APR2006 = dl(
        "directx9", "directx_apr2006_redist.exe",
        "dd8c3d401efe4561b67bd88475201b2f62f43cd23e4acc947bb34a659fa74952", 52_000_000,
        "https://web.archive.org/web/20100920035904/https://download.microsoft.com/download/3/9/7/3972f80c-5711-4e14-9483-959d48a2d03b/directx_apr2006_redist.exe",
    )
    // winetricks records no hash for the two D3D compiler cabs; these are the
    // SHA-256 of the files as served by the official URLs above, measured
    // 2026-12-25.
    val D3DCOMPILER47_X86 = dl(
        "d3dcompiler_47", "2630bae9681db6a9f6722366f47d055c.cab",
        "d0440eb81c532dc23639c0c63f2fcde9deddb23bb4cce01c19ac6b96cc3e269d", 1_488_323,
        "https://download.microsoft.com/download/B/0/C/B0C80BA3-8AD6-4958-810B-6882485230B5/standalonesdk/Installers/2630bae9681db6a9f6722366f47d055c.cab",
    )
    val D3DCOMPILER47_X64 = dl(
        "d3dcompiler_47", "61d57a7a82309cd161a854a6f4619e52.cab",
        "f736e161547095bb8d98c636b85fdfeb4070fefeee3c3745db3ce88f6eb1d9de", 1_776_364,
        "https://download.microsoft.com/download/B/0/C/B0C80BA3-8AD6-4958-810B-6882485230B5/standalonesdk/Installers/61d57a7a82309cd161a854a6f4619e52.cab",
    )

    private fun fontDownload(fileName: String, sha256: String) = dl(
        "corefonts", fileName, sha256, 600_000,
        "https://github.com/pushcx/corefonts/raw/master/$fileName",
    )

    // ------------------------------------------------------------------
    // Steps: the unit of work a verb is made of. AgmRuntimeInstaller
    // interprets them; keeping them data makes every verb reviewable
    // against its winetricks definition.
    // ------------------------------------------------------------------

    sealed interface Source {
        data class Downloaded(val download: Download) : Source
        /** A file inside the per-pass scratch directory, '/'-separated. */
        data class Scratch(val path: String) : Source
        /** A file inside the Wine prefix, '/'-separated, relative to the prefix root. */
        data class Prefix(val path: String) : Source
    }

    sealed interface Step {
        data class Fetch(val download: Download) : Step

        /**
         * Extracts entries matching [pattern] (a 7-Zip include pattern,
         * matched case-sensitively against archive paths) from [from] into
         * scratch subdir [into]. With [carveCab], the source is first scanned
         * for an embedded cabinet (the Windows 7 SP1 packages wrap theirs in
         * a PE resource stream that 7-Zip will not open directly; cabextract,
         * which winetricks uses, finds it by signature — so do we).
         */
        data class Extract(val from: Source, val pattern: String, val into: String, val carveCab: Boolean = false) : Step

        /** Extracts entries matching any of [entryGlobs] from every archive in scratch dir [fromDir] whose name matches [archiveGlob] (both matched case-insensitively, cabextract-style). */
        data class ExtractFromArchives(val fromDir: String, val archiveGlob: String, val entryGlobs: List<String>, val into: String) : Step

        /** Copies one file found under scratch [stage] into the prefix at [dest], recording its hash in the stamp. */
        data class PlaceFile(val stage: String, val fileName: String, val dest: String) : Step

        /** Copies every file under scratch [stage] whose name matches [glob] into prefix dir [destDir], recording hashes. */
        data class PlaceFiles(val stage: String, val glob: String, val destDir: String, val lowercaseNames: Boolean = false) : Step

        /** Copies a file into the prefix staging dir so guest commands can reach it as C:\voxdeck-runtimes\<asName>. */
        data class StageForGuest(val from: Source, val fileName: String, val asName: String = fileName) : Step

        /** Runs one guest shell command (`wine ...`) through the launcher. [envPrefix] is prepended, shell-style. */
        data class Guest(val command: String, val envPrefix: String? = null, val wineserverWait: Boolean = false) : Step

        /** Registers a DLL already placed in the prefix with the regsvr32 of matching bitness. */
        data class Regsvr(val dll: String, val bitness: Int) : Step

        /** Registers every DLL matching [glob] in the prefix's syswow64 with the 32-bit regsvr32 (winetricks' xact does this). */
        data class RegsvrPlaced(val glob: String) : Step

        /** One registry write, batched with its neighbours into a single regedit import. */
        data class Reg(val write: RegWrite) : Step

        /** `wine winecfg -v <version>` plus a wineserver wait — winetricks' w_set_winver. */
        data class SetWinver(val version: String) : Step

        /** winetricks' remove_mono: uninstall Wine Mono, drop its .NET registry keys and its mscoree. */
        data object RemoveMono : Step

        /** Copies a file inside the prefix; the first existing candidate wins (winetricks symlinks here; a copy is equivalent inside one prefix). */
        data class CopyInPrefix(val fromCandidates: List<String>, val to: String) : Step

        data class TouchPrefixFile(val path: String) : Step
    }

    enum class RegType { SZ, DWORD }

    data class RegWrite(
        val key: String,
        val valueName: String?,
        val type: RegType = RegType.SZ,
        val data: String = "",
        val deleteKey: Boolean = false,
    )

    /** A winetricks DLL override: HKCU\Software\Wine\DllOverrides, e.g. "quartz"="native,builtin". */
    fun dllOverride(dll: String, mode: String): Step =
        Step.Reg(RegWrite("HKEY_CURRENT_USER\\Software\\Wine\\DllOverrides", dll, RegType.SZ, mode))

    fun fontRegistration(fileName: String, displayName: String): List<Step> {
        val shown = if (fileName.endsWith(".ttf", ignoreCase = true)) "$displayName (TrueType)" else displayName
        return listOf(
            Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts", shown, RegType.SZ, fileName)),
            Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Windows\\CurrentVersion\\Fonts", shown, RegType.SZ, fileName)),
        )
    }

    // ------------------------------------------------------------------
    // Probes: how we know a verb is really in the prefix.
    // ------------------------------------------------------------------

    sealed interface Probe {
        /** Every file this verb placed still exists with the hash recorded when it was placed. Requires a stamp entry; an empty file set means the stamp alone is the evidence. */
        data object StampedFiles : Probe

        /** The verb's stamp entry exists and this prefix-relative file exists. */
        data class StampedAndFile(val path: String) : Probe

        /** Any needle appears in the named registry file (system.reg / user.reg) of the prefix. */
        data class RegistryText(val regFile: String, val needles: List<String>) : Probe

        data class FileExists(val path: String) : Probe

        /** The prefix reports this Windows version (the CurrentVersion value, e.g. "6.1" for Windows 7). */
        data class WinverIs(val currentVersion: String) : Probe

        data class AnyOf(val probes: List<Probe>) : Probe
        data class AllOf(val probes: List<Probe>) : Probe
    }

    enum class Support { APPLY, PROVIDED_BY_BRIDGE, UNSUPPORTED }

    data class Verb(
        val name: String,
        val displayName: String,
        val support: Support,
        val steps: List<Step> = emptyList(),
        val probe: Probe? = null,
        /** When false, a passing probe alone proves the runtime (e.g. a game or Steam installed it first); when true, our own stamp must also be present. */
        val stampRequired: Boolean = true,
    )

    // ------------------------------------------------------------------
    // The verb catalog. Every definition follows its winetricks namesake
    // step for step; deviations are commented where they exist.
    // ------------------------------------------------------------------

    private fun win7sp1DllVerb(
        name: String,
        displayName: String,
        x86Path: String,
        x64Path: String,
        fileName: String,
        overrideMode: String?,
        regsvr: Boolean,
    ): Verb {
        val steps = mutableListOf<Step>(
            Step.Fetch(WIN7SP1_X86),
            Step.Fetch(WIN7SP1_X64),
            Step.Extract(Source.Downloaded(WIN7SP1_X86), x86Path, "$name-32", carveCab = true),
            Step.Extract(Source.Downloaded(WIN7SP1_X64), x64Path, "$name-64", carveCab = true),
            Step.PlaceFile("$name-32", fileName, "$SYSWOW64/$fileName"),
            Step.PlaceFile("$name-64", fileName, "$SYSTEM32/$fileName"),
        )
        if (overrideMode != null) steps += dllOverride(fileName.removeSuffix(".dll"), overrideMode)
        if (regsvr) {
            steps += Step.Regsvr(fileName, 32)
            steps += Step.Regsvr(fileName, 64)
        }
        return Verb(name, displayName, Support.APPLY, steps, Probe.StampedFiles)
    }

    /** The DirectMusic family: one DLL out of the February 2010 DirectX redistributable's dxnt.cab. */
    private fun dxntDllVerb(name: String, displayName: String, overrideMode: String, regsvr: Boolean): Verb {
        val steps = mutableListOf<Step>(
            Step.Fetch(DX_FEB2010),
            Step.Extract(Source.Downloaded(DX_FEB2010), "dxnt.cab", "dxnt"),
            Step.Extract(Source.Scratch("dxnt/dxnt.cab"), "$name.dll", name),
            Step.PlaceFile(name, "$name.dll", "$SYSWOW64/$name.dll"),
            dllOverride(name, overrideMode),
        )
        if (regsvr) steps += Step.Regsvr("$name.dll", 32)
        return Verb(name, displayName, Support.APPLY, steps, Probe.StampedFiles)
    }

    private val QUARTZ_X86 = "x86_microsoft-windows-directshow-core_31bf3856ad364e35_6.1.7601.17514_none_a877a1cc4c284497/quartz.dll"
    private val QUARTZ_X64 = "amd64_microsoft-windows-directshow-core_31bf3856ad364e35_6.1.7601.17514_none_04963d500485b5cd/quartz.dll"
    private val GDIPLUS_X86 = "x86_microsoft.windows.gdiplus_6595b64144ccf1df_1.1.7601.17514_none_72d18a4386696c80/gdiplus.dll"
    private val GDIPLUS_X64 = "amd64_microsoft.windows.gdiplus_6595b64144ccf1df_1.1.7601.17514_none_2b24536c71ed437a/gdiplus.dll"

    private val FONT_PACKAGES: List<Pair<Download, List<Pair<String, String>>>> = listOf(
        fontDownload("andale32.exe", "0524fe42951adc3a7eb870e32f0920313c71f170c859b5f770d82b4ee111e970") to
            listOf("andalemo.ttf" to "Andale Mono"),
        fontDownload("arial32.exe", "85297a4d146e9c87ac6f74822734bdee5f4b2a722d7eaa584b7f2cbf76f478f6") to
            listOf(
                "arial.ttf" to "Arial", "arialbd.ttf" to "Arial Bold",
                "arialbi.ttf" to "Arial Bold Italic", "ariali.ttf" to "Arial Italic",
            ),
        fontDownload("arialb32.exe", "a425f0ffb6a1a5ede5b979ed6177f4f4f4fdef6ae7c302a7b7720ef332fec0a8") to
            listOf("ariblk.ttf" to "Arial Black"),
        fontDownload("comic32.exe", "9c6df3feefde26d4e41d4a4fe5db2a89f9123a772594d7f59afd062625cd204e") to
            listOf("comic.ttf" to "Comic Sans MS", "comicbd.ttf" to "Comic Sans MS Bold"),
        fontDownload("courie32.exe", "bb511d861655dde879ae552eb86b134d6fae67cb58502e6ff73ec5d9151f3384") to
            listOf(
                "cour.ttf" to "Courier New", "courbd.ttf" to "Courier New Bold",
                "courbi.ttf" to "Courier New Bold Italic", "couri.ttf" to "Courier New Italic",
            ),
        fontDownload("georgi32.exe", "2c2c7dcda6606ea5cf08918fb7cd3f3359e9e84338dc690013f20cd42e930301") to
            listOf(
                "georgia.ttf" to "Georgia", "georgiab.ttf" to "Georgia Bold",
                "georgiai.ttf" to "Georgia Italic", "georgiaz.ttf" to "Georgia Bold Italic",
            ),
        fontDownload("impact32.exe", "6061ef3b7401d9642f5dfdb5f2b376aa14663f6275e60a51207ad4facf2fccfb") to
            listOf("impact.ttf" to "Impact"),
        fontDownload("times32.exe", "db56595ec6ef5d3de5c24994f001f03b2a13e37cee27bc25c58f6f43e8f807ab") to
            listOf(
                "times.ttf" to "Times New Roman", "timesbd.ttf" to "Times New Roman Bold",
                "timesbi.ttf" to "Times New Roman Bold Italic", "timesi.ttf" to "Times New Roman Italic",
            ),
        fontDownload("trebuc32.exe", "5a690d9bb8510be1b8b4fe49f1f2319651fe51bbe54775ddddd8ef0bd07fdac9") to
            listOf(
                "trebuc.ttf" to "Trebuchet MS", "trebucbd.ttf" to "Trebuchet MS Bold",
                "trebucbi.ttf" to "Trebuchet MS Bold Italic", "trebucit.ttf" to "Trebuchet MS Italic",
            ),
        fontDownload("verdan32.exe", "c1cb61255e363166794e47664e2f21af8e3a26cb6346eb8d2ae2fa85dd5aad96") to
            listOf(
                "verdana.ttf" to "Verdana", "verdanab.ttf" to "Verdana Bold",
                "verdanai.ttf" to "Verdana Italic", "verdanaz.ttf" to "Verdana Bold Italic",
            ),
        fontDownload("webdin32.exe", "64595b5abc1080fba8610c5c34fab5863408e806aafe84653ca8575bed17d75a") to
            listOf("webdings.ttf" to "Webdings"),
    )

    private fun corefontsVerb(): Verb {
        val steps = mutableListOf<Step>()
        for ((download, fonts) in FONT_PACKAGES) {
            val stage = "font-" + download.fileName.removeSuffix(".exe")
            steps += Step.Fetch(download)
            steps += Step.Extract(Source.Downloaded(download), "*", stage)
            steps += Step.PlaceFiles(stage, "*.ttf", FONTS_DIR, lowercaseNames = true)
            for ((fileName, displayName) in fonts) {
                steps += fontRegistration(fileName, displayName)
            }
        }
        steps += Step.TouchPrefixFile("$FONTS_DIR/corefonts.installed")
        return Verb(
            "corefonts", "Core fonts", Support.APPLY, steps,
            Probe.AllOf(listOf(Probe.StampedFiles, Probe.FileExists("$FONTS_DIR/corefonts.installed"))),
        )
    }

    private fun dotnetVerb(
        name: String,
        displayName: String,
        download: Download,
        installerArgs: String,
        winverBefore: String,
        workaroundFile: String?,
    ): Verb {
        val steps = mutableListOf<Step>(
            Step.RemoveMono,
            Step.SetWinver(winverBefore),
            Step.Fetch(download),
            Step.StageForGuest(Source.Downloaded(download), download.fileName),
            Step.Guest(
                "wine C:\\\\voxdeck-runtimes\\\\${download.fileName} $installerArgs",
                envPrefix = "WINEDLLOVERRIDES=fusion=b",
                wineserverWait = true,
            ),
            dllOverride("mscoree", "native"),
        )
        if (workaroundFile != null) steps += Step.TouchPrefixFile("drive_c/windows/$workaroundFile")
        val probe = if (workaroundFile != null) {
            Probe.AnyOf(
                listOf(
                    Probe.FileExists("drive_c/windows/$workaroundFile"),
                    Probe.StampedAndFile("drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll"),
                ),
            )
        } else {
            Probe.StampedAndFile("drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll")
        }
        return Verb(name, displayName, Support.APPLY, steps, probe)
    }

    val VERBS: Map<String, Verb> = run {
        val verbs = mutableListOf<Verb>()

        // Windows version setters (winetricks w_set_winver; the reported
        // version is global to the shared prefix, exactly as it is in
        // upstream audiogame-manager's single shared prefix).
        verbs += Verb("win7", "Windows 7 mode", Support.APPLY, listOf(Step.SetWinver("win7")), Probe.WinverIs("6.1"), stampRequired = false)
        verbs += Verb("win10", "Windows 10 mode", Support.APPLY, listOf(Step.SetWinver("win10")), Probe.WinverIs("10.0"), stampRequired = false)
        verbs += Verb("win8", "Windows 8 mode", Support.APPLY, listOf(Step.SetWinver("win8")), Probe.WinverIs("6.2"), stampRequired = false)
        verbs += Verb("win81", "Windows 8.1 mode", Support.APPLY, listOf(Step.SetWinver("win81")), Probe.WinverIs("6.3"), stampRequired = false)
        verbs += Verb("vista", "Windows Vista mode", Support.APPLY, listOf(Step.SetWinver("vista")), Probe.WinverIs("6.0"), stampRequired = false)
        verbs += Verb(
            "winxp", "Windows XP mode", Support.APPLY, listOf(Step.SetWinver("winxp")),
            Probe.AnyOf(listOf(Probe.WinverIs("5.1"), Probe.WinverIs("5.2"))), stampRequired = false,
        )
        verbs += Verb("win2k", "Windows 2000 mode", Support.APPLY, listOf(Step.SetWinver("win2k")), Probe.WinverIs("5.0"), stampRequired = false)

        // vb6run: the XP SP3 package's msvbvm60.dl_ is itself a one-file
        // cabinet, so it is extracted twice — the same two passes cabextract
        // makes in one.
        verbs += Verb(
            "vb6run", "Visual Basic 6 runtime", Support.APPLY,
            listOf(
                Step.Fetch(XPSP3),
                Step.Extract(Source.Downloaded(XPSP3), "i386/msvbvm60.dl_", "vb6run"),
                Step.Extract(Source.Scratch("vb6run/msvbvm60.dl_"), "*", "vb6run-out"),
                Step.PlaceFile("vb6run-out", "msvbvm60.dll", "$SYSWOW64/msvbvm60.dll"),
            ),
            Probe.StampedFiles,
        )
        verbs += Verb(
            "msvcrt40", "Visual C runtime 4.0", Support.APPLY,
            listOf(
                Step.Fetch(XPSP3),
                Step.Extract(Source.Downloaded(XPSP3), "i386/msvcrt40.dl_", "msvcrt40"),
                Step.Extract(Source.Scratch("msvcrt40/msvcrt40.dl_"), "*", "msvcrt40-out"),
                Step.PlaceFile("msvcrt40-out", "msvcrt40.dll", "$SYSWOW64/msvcrt40.dll"),
                dllOverride("msvcrt40", "native,builtin"),
            ),
            Probe.StampedFiles,
        )
        verbs += Verb(
            "dx8vb", "DirectX 8 for Visual Basic", Support.APPLY,
            listOf(
                Step.Fetch(DX8VB),
                Step.Extract(Source.Downloaded(DX8VB), "dx8vb.dll", "dx8vb"),
                Step.PlaceFile("dx8vb", "dx8vb.dll", "$SYSWOW64/dx8vb.dll"),
                dllOverride("dx8vb", "native"),
            ),
            Probe.StampedFiles,
        )
        verbs += win7sp1DllVerb("quartz", "DirectShow (quartz)", QUARTZ_X86, QUARTZ_X64, "quartz.dll", "native,builtin", regsvr = true)
        verbs += win7sp1DllVerb("gdiplus", "GDI+", GDIPLUS_X86, GDIPLUS_X64, "gdiplus.dll", "native", regsvr = false)

        // mfc42: winetricks runs the VC6 redistributable setup once under
        // Wine purely to make it unpack vcredist.exe, then cabextracts the
        // MFC DLLs out of that. The guest run below is that same unpack.
        verbs += Verb(
            "mfc42", "MFC 4.2", Support.APPLY,
            listOf(
                Step.Fetch(VC6REDIST),
                Step.StageForGuest(Source.Downloaded(VC6REDIST), VC6REDIST.fileName),
                Step.Guest(
                    "wine C:\\\\voxdeck-runtimes\\\\${VC6REDIST.fileName} /T:C:\\\\voxdeck-runtimes\\\\vc6tmp /c /q",
                    wineserverWait = true,
                ),
                Step.Extract(Source.Prefix("$STAGING_DIR/vc6tmp/vcredist.exe"), "mfc42*.dll", "mfc42"),
                Step.PlaceFiles("mfc42", "mfc42*.dll", SYSWOW64),
            ),
            Probe.StampedFiles,
        )

        verbs += corefontsVerb()

        verbs += Verb(
            "xna40", "XNA Framework 4.0", Support.APPLY,
            listOf(
                Step.Fetch(XNA40),
                Step.StageForGuest(Source.Downloaded(XNA40), XNA40.fileName),
                Step.Guest("wine msiexec /quiet /i C:\\\\voxdeck-runtimes\\\\${XNA40.fileName}", wineserverWait = true),
            ),
            Probe.AnyOf(
                listOf(
                    Probe.RegistryText("system.reg", listOf("Microsoft XNA Framework Redistributable 4.0")),
                    Probe.FileExists("drive_c/Program Files (x86)/Microsoft XNA"),
                ),
            ),
            stampRequired = false,
        )

        // speechsdk: winetricks installs the SDK's MSI under a Windows 2000
        // version setting (the redistributable half refuses newer), links
        // sapi.dll into Speech\Common, and leaves the prefix at Windows XP
        // because SAPI 5.1 breaks on Vista+. All three quirks are kept.
        // Note the launch-time speech bridge stages its own sapi.dll into
        // syswow64 on every launch, after this pass, so VoxDeck speech keeps
        // working; the SDK payload stays available to games that probe for it.
        verbs += Verb(
            "speechsdk", "Microsoft Speech SDK 5.1", Support.APPLY,
            listOf(
                Step.Fetch(SPEECHSDK),
                Step.Extract(Source.Downloaded(SPEECHSDK), "Microsoft Speech SDK 5.1.msi", "speechsdk"),
                Step.StageForGuest(Source.Scratch("speechsdk"), "Microsoft Speech SDK 5.1.msi", asName = "SpeechSDK51.msi"),
                Step.SetWinver("win2k"),
                Step.Guest("wine msiexec /i C:\\\\voxdeck-runtimes\\\\SpeechSDK51.msi /q", wineserverWait = true),
                Step.CopyInPrefix(
                    listOf(
                        "drive_c/Program Files (x86)/Common Files/Microsoft Shared/Speech/sapi.dll",
                        "drive_c/Program Files/Common Files/Microsoft Shared/Speech/sapi.dll",
                    ),
                    "drive_c/windows/syswow64/Speech/Common/sapi.dll",
                ),
                dllOverride("sapi", "native"),
                Step.SetWinver("winxp"),
            ),
            Probe.AnyOf(
                listOf(
                    Probe.RegistryText("system.reg", listOf("Microsoft Speech SDK 5.1")),
                    Probe.FileExists("drive_c/Program Files (x86)/Common Files/Microsoft Shared/Speech/sapi.dll"),
                    Probe.FileExists("drive_c/Program Files/Common Files/Microsoft Shared/Speech/sapi.dll"),
                ),
            ),
            stampRequired = false,
        )

        // The .NET verbs. Deviation from winetricks, stated plainly: it
        // chains (dotnet462 installs dotnet461 first, which installs
        // dotnet46, and so on down to dotnet40) because the NDP installers
        // under old Wine builds demanded the previous release. On this
        // Wine generation the top-level installer is applied directly; the
        // probe decides success, and a prefix where it refuses will report
        // the verb failed rather than pretend otherwise.
        verbs += dotnetVerb("dotnet462", ".NET Framework 4.6.2", DOTNET462, "/q /norestart", "win7", "dotnet462.installed.workaround")
        verbs += dotnetVerb("dotnet48", ".NET Framework 4.8", DOTNET48, "/q /norestart", "win7", "dotnet48.installed.workaround")
        verbs += Verb(
            "dotnet40", ".NET Framework 4.0", Support.APPLY,
            listOf(
                Step.RemoveMono,
                Step.SetWinver("winxp"),
                Step.Fetch(DOTNET40),
                Step.StageForGuest(Source.Downloaded(DOTNET40), DOTNET40.fileName),
                Step.Guest(
                    "wine C:\\\\voxdeck-runtimes\\\\${DOTNET40.fileName} /q /c:\"install.exe /q\"",
                    envPrefix = "WINEDLLOVERRIDES=fusion=b",
                    wineserverWait = true,
                ),
                dllOverride("mscoree", "native"),
                Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Install", RegType.DWORD, "1")),
                Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full", "Version", RegType.SZ, "4.0.30319")),
                Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Microsoft\\.NETFramework", "OnlyUseLatestCLR", RegType.DWORD, "1")),
                Step.Reg(RegWrite("HKEY_LOCAL_MACHINE\\Software\\Wow6432Node\\Microsoft\\.NETFramework", "OnlyUseLatestCLR", RegType.DWORD, "1")),
            ),
            Probe.StampedAndFile("drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll"),
        )

        verbs += Verb(
            "vcrun2008", "Visual C++ 2008 runtime", Support.APPLY,
            listOf(
                Step.Fetch(VCRUN2008_X86),
                Step.Fetch(VCRUN2008_X64),
                Step.StageForGuest(Source.Downloaded(VCRUN2008_X86), VCRUN2008_X86.fileName),
                Step.StageForGuest(Source.Downloaded(VCRUN2008_X64), VCRUN2008_X64.fileName),
                Step.Guest("wine C:\\\\voxdeck-runtimes\\\\${VCRUN2008_X86.fileName} /q", wineserverWait = true),
                Step.Guest("wine C:\\\\voxdeck-runtimes\\\\${VCRUN2008_X64.fileName} /q", wineserverWait = true),
            ) + listOf("atl90", "msvcm90", "msvcp90", "msvcr90", "vcomp90").map { dllOverride(it, "native,builtin") },
            Probe.AnyOf(
                listOf(
                    Probe.RegistryText("system.reg", listOf("Visual C++ 2008")),
                    Probe.StampedAndFile("drive_c/windows/system32/msvcr90.dll"),
                ),
            ),
            stampRequired = false,
        )
        verbs += Verb(
            "vcrun2019", "Visual C++ 2019 runtime", Support.APPLY,
            listOf(
                Step.Fetch(VCRUN2019_X86),
                Step.Fetch(VCRUN2019_X64),
                Step.StageForGuest(Source.Downloaded(VCRUN2019_X86), VCRUN2019_X86.fileName),
                Step.StageForGuest(Source.Downloaded(VCRUN2019_X64), VCRUN2019_X64.fileName),
                Step.Guest("wine C:\\\\voxdeck-runtimes\\\\${VCRUN2019_X86.fileName} /quiet /norestart", wineserverWait = true),
                Step.Guest("wine C:\\\\voxdeck-runtimes\\\\${VCRUN2019_X64.fileName} /quiet /norestart", wineserverWait = true),
            ) + (
                listOf(
                    "api-ms-win-crt-private-l1-1-0", "api-ms-win-crt-conio-l1-1-0", "api-ms-win-crt-heap-l1-1-0",
                    "api-ms-win-crt-locale-l1-1-0", "api-ms-win-crt-math-l1-1-0", "api-ms-win-crt-runtime-l1-1-0",
                    "api-ms-win-crt-stdio-l1-1-0", "api-ms-win-crt-time-l1-1-0", "atl140", "concrt140", "msvcp140",
                    "msvcp140_1", "msvcp140_2", "msvcp140_atomic_wait", "msvcp140_codecvt_ids", "vcamp140",
                    "vccorlib140", "vcomp140", "vcruntime140", "vcruntime140_1",
                ).map { dllOverride(it, "native,builtin") }
                ),
            Probe.AnyOf(
                listOf(
                    Probe.RegistryText("system.reg", listOf("Visual C++ 2015-2019", "Visual C++ 2019")),
                    Probe.StampedAndFile("drive_c/windows/system32/vcruntime140.dll"),
                ),
            ),
        )

        // DirectSound / DirectMusic / DirectPlay, all out of dxnt.cab.
        verbs += dxntDllVerb("dsound", "DirectSound", "native,builtin", regsvr = false)
        for ((name, display) in listOf(
            "dmband" to "DirectMusic band", "dmcompos" to "DirectMusic composer",
            "dmime" to "DirectMusic performance", "dmloader" to "DirectMusic loader",
            "dmscript" to "DirectMusic script", "dmstyle" to "DirectMusic style",
            "dmsynth" to "DirectMusic synthesizer", "dmusic" to "DirectMusic core",
            "dswave" to "DirectMusic wave",
        )) {
            verbs += dxntDllVerb(name, display, "native", regsvr = true)
        }
        verbs += Verb(
            "dmusic32", "DirectMusic 32", Support.APPLY,
            listOf(
                Step.Fetch(DX_APR2006),
                Step.Extract(Source.Downloaded(DX_APR2006), "DirectX.cab", "dxapr2006"),
                Step.Extract(Source.Scratch("dxapr2006/DirectX.cab"), "dmusic32.dll", "dmusic32"),
                Step.PlaceFile("dmusic32", "dmusic32.dll", "$SYSWOW64/dmusic32.dll"),
                dllOverride("dmusic32", "native"),
            ),
            Probe.StampedFiles,
        )
        // winetricks' directmusic is a meta-verb over the family above; its
        // only step of its own is the streamci override (marked FIXME there).
        // The parser expands the token to the family members as well.
        verbs += Verb(
            "directmusic", "DirectMusic", Support.APPLY,
            listOf(dllOverride("streamci", "native")),
            Probe.StampedFiles,
        )
        val directPlayFiles = listOf(
            "dplaysvr.exe", "dplayx.dll", "dpmodemx.dll", "dpnet.dll",
            "dpnhpast.dll", "dpnhupnp.dll", "dpnsvr.exe", "dpwsockx.dll",
        )
        verbs += Verb(
            "directplay", "DirectPlay", Support.APPLY,
            listOf(
                Step.Fetch(DX_FEB2010),
                Step.Extract(Source.Downloaded(DX_FEB2010), "dxnt.cab", "dxnt"),
                Step.Extract(Source.Scratch("dxnt/dxnt.cab"), "*", "directplay"),
            ) + directPlayFiles.map { Step.PlaceFile("directplay", it, "$SYSWOW64/$it") } +
                listOf("dplaysvr.exe", "dplayx", "dpmodemx", "dpnet", "dpnhpast", "dpnhupnp", "dpnsvr.exe", "dpwsockx")
                    .map { dllOverride(it, "native") } +
                listOf("dplayx.dll", "dpnet.dll", "dpnhpast.dll", "dpnhupnp.dll").map { Step.Regsvr(it, 32) },
            Probe.StampedFiles,
        )

        // xact: every monthly XACT/XAudio/X3DAudio cab in the June 2010
        // redistributable, DLLs into syswow64, winetricks' override table.
        val xactOverrides = mutableListOf<String>()
        for (i in 0..7) xactOverrides += "xaudio2_$i"
        for (i in 0..7) xactOverrides += "x3daudio1_$i"
        for (i in 1..5) xactOverrides += "xapofx1_$i"
        for (i in 0..10) xactOverrides += "xactengine2_$i"
        for (i in 0..7) xactOverrides += "xactengine3_$i"
        verbs += Verb(
            "xact", "XACT and XAudio", Support.APPLY,
            listOf(
                Step.Fetch(DX_JUN2010),
                Step.Extract(Source.Downloaded(DX_JUN2010), "*.cab", "xact-cabs"),
                Step.ExtractFromArchives(
                    "xact-cabs", "*_x86.cab",
                    listOf("xactengine*.dll", "xaudio*.dll", "x3daudio*.dll", "xapofx*.dll"),
                    "xact-dlls",
                ),
                Step.PlaceFiles("xact-dlls", "*.dll", SYSWOW64),
            ) + xactOverrides.map { dllOverride(it, "native,builtin") } +
                listOf(Step.RegsvrPlaced("xactengine*.dll")) +
                (0..7).map { Step.Regsvr("xaudio2_$it.dll", 32) },
            Probe.StampedFiles,
        )

        verbs += Verb(
            "d3dcompiler_47", "Direct3D compiler 47", Support.APPLY,
            listOf(
                Step.Fetch(D3DCOMPILER47_X86),
                Step.Fetch(D3DCOMPILER47_X64),
                Step.Extract(Source.Downloaded(D3DCOMPILER47_X86), "fila319f706acfa16d6707473ebf29bdc7f", "d3d47-32"),
                Step.Extract(Source.Downloaded(D3DCOMPILER47_X64), "fil3585cb2ea5db13cc0838f8d06b5c9679", "d3d47-64"),
                Step.PlaceFile("d3d47-32", "fila319f706acfa16d6707473ebf29bdc7f", "$SYSWOW64/d3dcompiler_47.dll"),
                Step.PlaceFile("d3d47-64", "fil3585cb2ea5db13cc0838f8d06b5c9679", "$SYSTEM32/d3dcompiler_47.dll"),
                dllOverride("d3dcompiler_47", "native"),
            ),
            Probe.StampedFiles,
        )

        // SAPI is not installed: VoxDeck's speech bridge IS its SAPI
        // implementation (it stages a SAPI 5 bridge DLL into the prefix and
        // registers SAPI.SpVoice on every launch). A recipe asking for
        // `sapi` is asking for working SAPI speech, which the bridge
        // provides; the plan reports it as provided, never as installed.
        verbs += Verb("sapi", "SAPI speech", Support.PROVIDED_BY_BRIDGE)

        verbs.associateBy { it.name }
    }

    /** Winetricks verbs VoxDeck recognises but cannot apply yet. They are reported to the player, never silently dropped. */
    val UNSUPPORTED_VERBS: Map<String, String> = mapOf(
        "wmp11" to "Windows Media Player 11",
        "mf" to "Media Foundation",
        "dotnet20" to ".NET Framework 2.0",
        "dotnet30" to ".NET Framework 3.0",
        "dotnet35" to ".NET Framework 3.5",
        "dotnet35sp1" to ".NET Framework 3.5 SP1",
        "dotnet45" to ".NET Framework 4.5",
        "dotnet46" to ".NET Framework 4.6",
        "dotnet461" to ".NET Framework 4.6.1",
        "dotnet471" to ".NET Framework 4.7.1",
        "dotnet472" to ".NET Framework 4.7.2",
        "vcrun2005" to "Visual C++ 2005 runtime",
        "vcrun2010" to "Visual C++ 2010 runtime",
        "vcrun2012" to "Visual C++ 2012 runtime",
        "vcrun2013" to "Visual C++ 2013 runtime",
        "vcrun2015" to "Visual C++ 2015 runtime",
        "vcrun2017" to "Visual C++ 2017 runtime",
        "vcrun2022" to "Visual C++ 2022 runtime",
        "d3dx9" to "Direct3D 9 extensions",
        "d3dx10" to "Direct3D 10 extensions",
        "d3dx11_43" to "Direct3D 11 extensions",
        "msxml6" to "MSXML 6",
        "physx" to "PhysX",
        "riched20" to "RichEdit 2.0",
        "fakejapanese" to "Japanese font substitution",
        "dxvk" to "DXVK",
    )

    /** Meta-verbs that stand for a family, expanded at plan time the way winetricks' w_call does. */
    val EXPANSIONS: Map<String, List<String>> = mapOf(
        "directmusic" to listOf(
            "dmband", "dmcompos", "dmime", "dmloader", "dmscript", "dmstyle",
            "dmsynth", "dmusic", "dmusic32", "dsound", "dswave",
        ),
    )

    // ------------------------------------------------------------------
    // Recipe parsing and planning.
    // ------------------------------------------------------------------

    data class Plan(
        /** Verbs to apply, in recipe order, meta-verbs expanded. */
        val toApply: List<Verb>,
        /** Verbs whose need VoxDeck already meets another way (the speech bridge). */
        val providedByBridge: List<Verb>,
        /** Recognised verbs VoxDeck cannot apply yet, as (token, display name). */
        val unsupported: List<Pair<String, String>>,
    ) {
        val isEmpty: Boolean get() = toApply.isEmpty() && providedByBridge.isEmpty() && unsupported.isEmpty()

        /** Bytes the pending downloads will fetch, for the spoken first-launch warning. */
        fun downloadBytes(verbs: List<Verb>): Long {
            val seen = mutableSetOf<String>()
            var total = 0L
            for (verb in verbs) {
                for (step in verb.steps) {
                    if (step is Step.Fetch && seen.add(step.download.cacheKey + "/" + step.download.fileName)) {
                        total += step.download.approxBytes
                    }
                }
            }
            return total
        }
    }

    /**
     * The known-verb tokens in a recipe's winetricks list, in order, without
     * duplicates. Most catalog lists are tokenized shell commands, not verb
     * lists; anything that is not a known verb name is part of one of those
     * commands and is ignored here (it keeps its existing meaning elsewhere,
     * e.g. in [AudiogameInstaller.sevenZExtractionTarget]).
     */
    fun verbTokens(tokens: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (token in tokens) {
            val name = token.trim()
            if (name in VERBS || name in UNSUPPORTED_VERBS) seen += name
        }
        return seen.toList()
    }

    fun plan(recipe: AudiogameRecipe): Plan {
        val toApply = mutableListOf<Verb>()
        val provided = mutableListOf<Verb>()
        val unsupported = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        fun add(name: String) {
            if (!seen.add(name)) return
            val verb = VERBS[name]
            when {
                verb == null -> UNSUPPORTED_VERBS[name]?.let { unsupported += name to it }
                verb.support == Support.APPLY -> toApply += verb
                verb.support == Support.PROVIDED_BY_BRIDGE -> provided += verb
                else -> unsupported += name to verb.displayName
            }
            EXPANSIONS[name]?.forEach(::add)
        }
        verbTokens(recipe.winetricks).forEach(::add)
        return Plan(toApply, provided, unsupported)
    }

    // ------------------------------------------------------------------
    // The applied-state stamp: one line per verb, one per placed file.
    // Written only after a verb's probe passes. A prefix copied from a
    // desktop winetricks install has no stamp, so installer-style verbs
    // additionally accept registry/file evidence (their stampRequired is
    // false); file-placement verbs trust the stamp's hashes, which is what
    // makes "applied" mean the Microsoft file is still the one in place.
    // ------------------------------------------------------------------

    data class StampEntry(val appliedAtMillis: Long, val files: Map<String, String>)

    class Stamp(val entries: Map<String, StampEntry>) {
        fun serialize(): String {
            val out = StringBuilder("# voxdeck winetricks stamp v1\n")
            for ((verb, entry) in entries.toSortedMap()) {
                out.append("verb ").append(verb).append(' ').append(entry.appliedAtMillis).append('\n')
                for ((path, sha) in entry.files.toSortedMap()) {
                    out.append("file ").append(verb).append(' ').append(sha).append(' ').append(path).append('\n')
                }
            }
            return out.toString()
        }

        companion object {
            fun parse(text: String): Stamp {
                val verbs = mutableMapOf<String, Long>()
                val files = mutableMapOf<String, MutableMap<String, String>>()
                for (line in text.lineSequence()) {
                    val parts = line.split(' ')
                    when {
                        parts.size >= 3 && parts[0] == "verb" ->
                            verbs[parts[1]] = parts[2].toLongOrNull() ?: 0L
                        parts.size >= 4 && parts[0] == "file" ->
                            files.getOrPut(parts[1]) { mutableMapOf() }[parts.drop(3).joinToString(" ")] = parts[2]
                    }
                }
                val entries = verbs.mapValues { (name, at) -> StampEntry(at, files[name] ?: emptyMap()) }
                return Stamp(entries)
            }

            fun read(prefixDir: File): Stamp {
                val file = File(prefixDir, STAMP_FILE)
                if (!file.isFile) return Stamp(emptyMap())
                return try {
                    parse(file.readText())
                } catch (e: Exception) {
                    Stamp(emptyMap())
                }
            }
        }

        fun write(prefixDir: File) {
            val file = File(prefixDir, STAMP_FILE)
            file.writeText(serialize())
        }

        fun withEntry(verb: String, entry: StampEntry): Stamp = Stamp(entries + (verb to entry))
    }

    // ------------------------------------------------------------------
    // Probe evaluation.
    // ------------------------------------------------------------------

    fun isApplied(verb: Verb, prefixDir: File, stamp: Stamp): Boolean {
        if (verb.support != Support.APPLY) return verb.support == Support.PROVIDED_BY_BRIDGE
        if (verb.stampRequired && verb.name !in stamp.entries) return false
        val probe = verb.probe ?: return verb.name in stamp.entries
        return evaluate(probe, verb, prefixDir, stamp)
    }

    fun evaluate(probe: Probe, verb: Verb, prefixDir: File, stamp: Stamp): Boolean = when (probe) {
        is Probe.StampedFiles -> {
            val entry = stamp.entries[verb.name]
            entry != null && entry.files.all { (path, sha) ->
                val file = File(prefixDir, path)
                file.isFile && sha256Hex(file) == sha
            }
        }
        is Probe.StampedAndFile ->
            verb.name in stamp.entries && File(prefixDir, probe.path).isFile
        is Probe.RegistryText -> {
            val reg = File(prefixDir, probe.regFile)
            reg.isFile && try {
                val text = reg.readText()
                probe.needles.any { it in text }
            } catch (e: Exception) {
                false
            }
        }
        is Probe.FileExists -> File(prefixDir, probe.path).isFile
        is Probe.WinverIs -> currentVersionValue(prefixDir) == probe.currentVersion
        is Probe.AnyOf -> probe.probes.any { evaluate(it, verb, prefixDir, stamp) }
        is Probe.AllOf -> probe.probes.all { evaluate(it, verb, prefixDir, stamp) }
    }

    /**
     * The prefix's reported Windows version: the CurrentVersion value of
     * HKLM\Software\Microsoft\Windows NT\CurrentVersion in system.reg, or
     * null when the prefix has no readable value.
     */
    fun currentVersionValue(prefixDir: File): String? {
        val reg = File(prefixDir, "system.reg")
        if (!reg.isFile) return null
        val target = "software\\microsoft\\windows nt\\currentversion"
        var inSection = false
        return try {
            reg.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith("[")) {
                        val path = line.substring(1, line.indexOf(']').takeIf { it > 0 } ?: line.length)
                            .replace("\\\\", "\\").lowercase()
                        inSection = path == target || path.endsWith("\\$target")
                        continue
                    }
                    if (inSection && line.startsWith("\"CurrentVersion\"=")) {
                        return@useLines line.substringAfter('=').trim().trim('"')
                    }
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // .reg rendering: registry steps are batched into one import file.
    // ------------------------------------------------------------------

    fun renderRegFile(writes: List<RegWrite>): String {
        val out = StringBuilder("Windows Registry Editor Version 5.00\r\n")
        var currentKey: String? = null
        for (write in writes) {
            if (write.deleteKey) {
                out.append("\r\n[-").append(write.key).append("]\r\n")
                currentKey = null
                continue
            }
            if (write.key != currentKey) {
                out.append("\r\n[").append(write.key).append("]\r\n")
                currentKey = write.key
            }
            val name = write.valueName
            if (name == null) {
                out.append("@=")
            } else {
                out.append('"').append(escapeReg(name)).append("\"=")
            }
            when (write.type) {
                RegType.SZ -> out.append('"').append(escapeReg(write.data)).append('"')
                RegType.DWORD -> {
                    val value = write.data.toLongOrNull(16) ?: write.data.toLongOrNull() ?: 0L
                    out.append("dword:").append(value.toString(16).padStart(8, '0'))
                }
            }
            out.append("\r\n")
        }
        return out.toString()
    }

    private fun escapeReg(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")

    // ------------------------------------------------------------------
    // Small shared helpers.
    // ------------------------------------------------------------------

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Case-insensitive glob match for one file name; `*` and `?` wildcards. */
    fun nameMatchesGlob(name: String, glob: String): Boolean {
        val pattern = StringBuilder()
        for (c in glob) {
            when (c) {
                '*' -> pattern.append(".*")
                '?' -> pattern.append('.')
                else -> pattern.append(Regex.escape(c.toString()))
            }
        }
        return Regex(pattern.toString(), RegexOption.IGNORE_CASE).matches(name)
    }

    /**
     * Finds an embedded cabinet in a self-extracting package: returns the
     * (offset, length) of the largest MSCF cabinet whose declared length
     * fits inside the file, or null. This is the scan cabextract performs;
     * the Windows SP1 packages need it because their cabinet rides inside a
     * PE resource stream.
     */
    fun findEmbeddedCabinet(bytes: ByteArray): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var index = 0
        while (true) {
            val found = indexOfMagic(bytes, index)
            if (found < 0) break
            if (found + 16 <= bytes.size) {
                val length = (bytes[found + 8].toInt() and 0xFF) or
                    ((bytes[found + 9].toInt() and 0xFF) shl 8) or
                    ((bytes[found + 10].toInt() and 0xFF) shl 16) or
                    ((bytes[found + 11].toInt() and 0xFF) shl 24)
                if (length > 0 && found + length <= bytes.size) {
                    if (best == null || length > best.second) best = found to length
                }
            }
            index = found + 4
        }
        return best
    }

    private fun indexOfMagic(bytes: ByteArray, from: Int): Int {
        var i = from
        while (i + 4 <= bytes.size) {
            if (bytes[i] == 'M'.code.toByte() && bytes[i + 1] == 'S'.code.toByte() &&
                bytes[i + 2] == 'C'.code.toByte() && bytes[i + 3] == 'F'.code.toByte()
            ) {
                return i
            }
            i++
        }
        return -1
    }
}

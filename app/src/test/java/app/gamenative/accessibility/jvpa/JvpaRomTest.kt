package app.gamenative.accessibility.jvpa

import app.gamenative.accessibility.agm.AudiogameRecipe
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaRomTest {

    private fun recipe(id: String, launcherExe: String) = AudiogameRecipe(
        id = id,
        name = id,
        installType = "zip",
        downloads = listOf("https://example.invalid/$id.zip"),
        launcherExe = launcherExe,
        silentArgs = "",
        winVer = "win10",
        wineArch = "win64",
        winetricks = emptyList(),
        usesSapi = false,
        usesTolkOrNvda = true,
        notes = "",
    )

    /** A spec whose known ROM is [content] itself, so placement can recognize it. */
    private fun specKnowing(content: ByteArray, canonicalName: String) = JvpaRomSpec(
        gameId = "test",
        romSubdirs = listOf("rom"),
        mode = JvpaRomMode.SINGLE,
        knownRoms = listOf(JvpaKnownRom(JvpaRom.crc32Hex(content), canonicalName)),
        extensions = setOf("gen", "sfc"),
    )

    @Test
    fun crc32MatchesKnownVector() {
        // The standard CRC-32 check value for the ASCII string "123456789".
        assertEquals("CBF43926", JvpaRom.crc32Hex("123456789".toByteArray(Charsets.US_ASCII)))
        assertEquals(
            "CBF43926",
            JvpaRom.crc32Hex(ByteArrayInputStream("123456789".toByteArray(Charsets.US_ASCII))),
        )
    }

    @Test
    fun bundledSpecsAreWellFormed() {
        assertEquals(13, JvpaRomSpecs.all.size)
        for (spec in JvpaRomSpecs.all) {
            assertTrue(spec.romSubdirs.isNotEmpty())
            assertTrue(spec.extensions.isNotEmpty())
            for (rom in spec.knownRoms) {
                assertTrue(
                    "${spec.gameId} CRC must be 8 upper-case hex chars: ${rom.crc32}",
                    rom.crc32.matches(Regex("[0-9A-F]{8}")),
                )
                assertTrue(rom.canonicalName.isNotBlank())
                assertTrue(
                    "${spec.gameId} canonical name must use an accepted extension",
                    spec.acceptsExtension(rom.canonicalName),
                )
            }
            for ((extension, subdir) in spec.subdirByExtension) {
                assertTrue(extension in spec.extensions)
                assertTrue(subdir in spec.romSubdirs)
            }
        }
        // Every live catalog game + legacy sor1/sor2 has a ROM spec.
        for (id in listOf(
            "sor", "sor1", "sor2", "brucelee", "fireemblem",
            "pokemon", "sf2turbo", "ffcollection", "dragonball",
            "tekken", "monkey", "r2r", "digimon",
        )) {
            assertTrue("Missing ROM spec for $id", JvpaRomSpecs.forGame(id) != null)
        }
    }

    @Test
    fun gameFolderIsTheLauncherExeParent() {
        val installDir = File("/tmp/install/sor1")
        val folder = JvpaRom.gameFolder(installDir, recipe("sor1", "street of rage/Streets Of Rage.exe"))
        assertEquals(File(installDir, "street of rage"), folder)
    }

    @Test
    fun placeRomSingleGameRecognizedUsesCanonicalName() {
        val gameFolder = createTempDir("jvpa-rom-test")
        try {
            val content = "fake mega drive rom".toByteArray()
            val spec = specKnowing(content, "Streets of Rage (World) (Rev A).gen")
            val placement = JvpaRom.placeRom(spec, gameFolder, "my dump.gen") {
                ByteArrayInputStream(content)
            }
            assertTrue(placement is JvpaRomPlacement.Placed)
            placement as JvpaRomPlacement.Placed
            assertTrue(placement.recognized)
            assertEquals("Streets of Rage (World) (Rev A).gen", placement.targetName)
            val placed = File(gameFolder, "rom/Streets of Rage (World) (Rev A).gen")
            assertTrue(placed.isFile)
            assertTrue(placed.readBytes().contentEquals(content))
            assertTrue(JvpaRom.isReady(gameFolder, spec))
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun placeRomSingleGameUnknownCrcUsesCanonicalNameButFlagsUnrecognized() {
        val gameFolder = createTempDir("jvpa-rom-test")
        try {
            val spec = JvpaRomSpecs.forGame("sor1")!!
            val placement = JvpaRom.placeRom(spec, gameFolder, "whatever.gen") {
                ByteArrayInputStream("not the right dump".toByteArray())
            }
            assertTrue(placement is JvpaRomPlacement.Placed)
            placement as JvpaRomPlacement.Placed
            assertFalse(placement.recognized)
            assertEquals("Streets of Rage (World) (Rev A).gen", placement.targetName)
            assertTrue(File(gameFolder, "rom/Streets of Rage (World) (Rev A).gen").isFile)
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun placeRomRejectsWrongExtension() {
        val gameFolder = createTempDir("jvpa-rom-test")
        try {
            val spec = JvpaRomSpecs.forGame("sor1")!!
            val placement = JvpaRom.placeRom(spec, gameFolder, "notes.txt") {
                ByteArrayInputStream("hello".toByteArray())
            }
            assertTrue(placement is JvpaRomPlacement.Rejected)
            assertFalse(File(gameFolder, "rom").exists())
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun placeRomCollectionKeepsRecognizedGamesSideBySide() {
        val gameFolder = createTempDir("jvpa-rom-test")
        try {
            val spec = JvpaRomSpecs.forGame("dragonball")!!
            // Build dumps whose CRCs are the manifest CRCs by using specs keyed
            // to the content, mirroring the collection's shape.
            val contentA = "butouden 1".toByteArray()
            val contentB = "hyper dimension".toByteArray()
            val collectionSpec = spec.copy(
                knownRoms = listOf(
                    JvpaKnownRom(JvpaRom.crc32Hex(contentA), "Dragon Ball Z - Super Butouden (Japan).sfc"),
                    JvpaKnownRom(JvpaRom.crc32Hex(contentB), "Dragon Ball Z - Hyper Dimension (Japan).sfc"),
                ),
            )
            val first = JvpaRom.placeRom(collectionSpec, gameFolder, "db1.sfc") { ByteArrayInputStream(contentA) }
            val second = JvpaRom.placeRom(collectionSpec, gameFolder, "dbhd.sfc") { ByteArrayInputStream(contentB) }
            assertTrue((first as JvpaRomPlacement.Placed).recognized)
            assertTrue((second as JvpaRomPlacement.Placed).recognized)
            val present = JvpaRom.presentRoms(gameFolder, collectionSpec).map { it.name }
            assertEquals(
                listOf(
                    "Dragon Ball Z - Hyper Dimension (Japan).sfc",
                    "Dragon Ball Z - Super Butouden (Japan).sfc",
                ),
                present,
            )
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun placeRomPokemonRoutesByExtensionAndKeepsName() {
        val gameFolder = createTempDir("jvpa-rom-test")
        try {
            val spec = JvpaRomSpecs.forGame("pokemon")!!
            val gba = JvpaRom.placeRom(spec, gameFolder, "Pokemon Emerald.gba") {
                ByteArrayInputStream("emerald".toByteArray())
            }
            val gb = JvpaRom.placeRom(spec, gameFolder, "Pokemon Red.gb") {
                ByteArrayInputStream("red".toByteArray())
            }
            assertTrue((gba as JvpaRomPlacement.Placed).recognized)
            assertEquals("Pokemon Emerald.gba", gba.targetName)
            assertTrue(File(gameFolder, "roms/gba/Pokemon Emerald.gba").isFile)
            assertTrue(File(gameFolder, "roms/gb/Pokemon Red.gb").isFile)
            assertEquals(2, JvpaRom.presentRoms(gameFolder, spec).size)
            assertTrue((gb as JvpaRomPlacement.Placed).recognized)
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun matchSpecPrefersKnownCrcThenAcceptAnythingRouting() {
        val specs = JvpaRomSpecs.all
        val sor = JvpaRomSpecs.forGame("sor")!!
        val knownCrc = sor.knownRoms.first().crc32
        assertEquals("sor", JvpaRom.matchSpec(specs, "dump.gen", knownCrc)?.gameId)
        // Unknown CRC: loose files are only attributed to the accept-anything
        // packages, by extension.
        assertEquals("pokemon", JvpaRom.matchSpec(specs, "Some Game.gba", "00000000")?.gameId)
        assertEquals("pokemon", JvpaRom.matchSpec(specs, "Some Game.nds", "00000000")?.gameId)
        assertEquals("ffcollection", JvpaRom.matchSpec(specs, "FF1.iso", "00000000")?.gameId)
        // Ambiguous or single-game types are never guessed.
        assertEquals(null, JvpaRom.matchSpec(specs, "Some Game.sfc", "00000000"))
        assertEquals(null, JvpaRom.matchSpec(specs, "Some Game.bin", "00000000"))
        assertEquals(null, JvpaRom.matchSpec(specs, "Some Game.gen", "00000000"))
        assertEquals(null, JvpaRom.matchSpec(specs, "readme.txt", "00000000"))
    }

    @Test
    fun newCollectionsAcceptTheirDiscAndRomFormats() {
        val gameFolder = createTempDir("jvpa-new-specs-test")
        try {
            val dbSpec = JvpaRomSpecs.forGame("dragonball")!!
            val fbPlacement = JvpaRom.placeRom(dbSpec, gameFolder, "Dragon Ball Final Bout.chd") {
                ByteArrayInputStream("ps1-disc".toByteArray())
            } as JvpaRomPlacement.Placed
            assertTrue("PS1 Final Bout disc should be recognized without CRC warning", fbPlacement.recognized)
            assertTrue(File(gameFolder, "roms/Dragon Ball Final Bout.chd").isFile)

            val monkeySpec = JvpaRomSpecs.forGame("monkey")!!
            assertTrue(monkeySpec.acceptsExtension("Escape from Monkey Island.iso"))
            assertTrue(monkeySpec.acceptsExtension("Escape from Monkey Island.chd"))

            val r2rSpec = JvpaRomSpecs.forGame("r2r")!!
            assertTrue(r2rSpec.acceptsExtension("Ready 2 Rumble Round 2.iso"))

            val digimonSpec = JvpaRomSpecs.forGame("digimon")!!
            assertTrue(digimonSpec.acceptsExtension("Digimon Rumble Arena.chd"))
        } finally {
            gameFolder.deleteRecursively()
        }
    }

    @Test
    fun ffcollectionAcceptsGbaRomsAndTekkenSpecMatchesRomsDir() {
        val specs = JvpaRomSpecs.all
        assertEquals("ffcollection", JvpaRom.matchSpec(specs, "ff5.gba", "7197117E")?.gameId)
        assertEquals("ffcollection", JvpaRom.matchSpec(specs, "ff6.gba", "D15DEBA5")?.gameId)

        val ffSpec = JvpaRomSpecs.forGame("ffcollection")!!
        val tekkenSpec = JvpaRomSpecs.forGame("tekken")!!
        assertEquals(listOf("roms"), tekkenSpec.romSubdirs)
        assertTrue(tekkenSpec.acceptsExtension("Tekken 3 (USA).chd"))

        val gameFolder = createTempDir("jvpa-ff-rom-test")
        try {
            val content = "ff6-test-bytes".toByteArray()
            val crc = JvpaRom.crc32Hex(content)
            val customSpec = ffSpec.copy(
                knownRoms = listOf(JvpaKnownRom(crc, "Final Fantasy VI Advance (Europe) (En,Fr,De,Es,It).gba")),
            )
            val placedKnown = JvpaRom.placeRom(customSpec, gameFolder, "ff6-user.gba") {
                ByteArrayInputStream(content)
            } as JvpaRomPlacement.Placed
            assertEquals("Final Fantasy VI Advance (Europe) (En,Fr,De,Es,It).gba", placedKnown.targetName)
            assertTrue(File(gameFolder, "rom/Final Fantasy VI Advance (Europe) (En,Fr,De,Es,It).gba").isFile)

            val placedCustom = JvpaRom.placeRom(ffSpec, gameFolder, "Final Fantasy V Advance (USA).gba") {
                ByteArrayInputStream("custom-gba".toByteArray())
            } as JvpaRomPlacement.Placed
            assertEquals("Final Fantasy V Advance (USA).gba", placedCustom.targetName)
            assertTrue(placedCustom.recognized)
        } finally {
            gameFolder.deleteRecursively()
        }
    }
}

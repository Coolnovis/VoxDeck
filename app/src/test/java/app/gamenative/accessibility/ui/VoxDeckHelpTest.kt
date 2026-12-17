package app.gamenative.accessibility.ui

import app.gamenative.accessibility.input.VoxDeckBuiltInGesturePresets
import app.gamenative.accessibility.input.VoxDeckGestureConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxDeckHelpTest {

    @Test
    fun `help catalog covers all gesture pads, top bar, and keyboard command sections`() {
        val sections = VoxDeckHelpContent.sections
        assertEquals(5, sections.size)
        assertTrue(sections.all { it.title.isNotBlank() && it.summary.isNotBlank() && it.entries.isNotEmpty() })

        val allInputs = sections.flatMap { it.entries }.map { it.input }
        assertTrue(allInputs.any { it.contains("3-finger swipe Up", ignoreCase = true) })
        assertTrue(allInputs.any { it.contains("3-finger swipe Down", ignoreCase = true) })
        assertTrue(allInputs.any { it.contains("2-finger tap", ignoreCase = true) })
        assertTrue(allInputs.any { it.contains("Shift + Escape", ignoreCase = true) })
        assertTrue(allInputs.any { it.contains("Tab / Shift + Tab", ignoreCase = true) })
    }

    @Test
    fun `all nine jvpa games resolve to dedicated profiles`() {
        val jvpaIds = listOf(
            "sor1", "sor2", "brucelee", "fireemblem", "pokemon",
            "sf2turbo", "ffcollection", "dragonball", "tekken",
        )
        for (id in jvpaIds) {
            val profile = VoxDeckGameControlsCatalog.resolve(gameId = id, gameName = null)
            assertTrue("Expected non-generic title for $id", profile.gameTitle != id && profile.gameTitle != "Game")
            assertTrue("Expected keyboardCommands for $id", profile.keyboardCommands.isNotEmpty())
            assertTrue("Expected activeGestures for $id", profile.activeGestures.isNotEmpty())
            assertTrue(
                "Expected RetroArch D-Pad binding for $id",
                profile.keyboardCommands.any { it.input.contains("Arrow", ignoreCase = true) },
            )
        }
    }

    @Test
    fun `flagship agm games resolve including crazy party live synced gestures`() {
        val agmIds = listOf(
            "crazy-party", "audiodisc", "manamon-2", "swamp", "swamp2",
            "rhythm-rage", "top-speed-2", "bop-it-emulator", "a-hero-s-call",
            "shadow-line", "bg-klondike-solitaire",
        )
        for (id in agmIds) {
            val profile = VoxDeckGameControlsCatalog.resolve(gameId = id, gameName = null)
            assertTrue("Expected keyboardCommands for $id", profile.keyboardCommands.isNotEmpty())
            assertTrue("Expected activeGestures for $id", profile.activeGestures.isNotEmpty())
        }

        val crazyParty = VoxDeckGameControlsCatalog.resolve(gameId = "crazy-party", gameName = "Crazy Party")
        assertTrue(crazyParty.plannedCustomGestures.any { it.input.contains("2-finger tap", ignoreCase = true) && it.action.contains("F") })
        assertTrue(crazyParty.plannedCustomGestures.any { it.input.contains("3-finger tap", ignoreCase = true) && it.action.contains("R") })

        val resolvedCrazy = VoxDeckBuiltInGesturePresets.resolve(VoxDeckGestureConfig(), "crazy-party")
        val liveSections = VoxDeckHelpContent.sectionsForGame(crazyParty, resolvedCrazy)
        val liveGestures = liveSections[1].entries
        assertTrue(liveGestures.any { it.input.equals("2-finger tap", ignoreCase = true) && it.action.contains("F") })
        assertTrue(liveGestures.any { it.input.equals("3-finger tap", ignoreCase = true) && it.action.contains("R") })
    }

    @Test
    fun `all ten accessibility mod recipes resolve by id and steam app id`() {
        val modIds = listOf(
            "ff1-pixel-remaster-sr",
            "ff2-pixel-remaster-sr",
            "ff3-pixel-remaster-sr",
            "ff4-pixel-remaster-sr",
            "ff5-pixel-remaster-sr",
            "ff6-pixel-remaster-sr",
            "persona-4-golden-access",
            "slay-the-spire-say-the-spire",
            "stardew-valley-access",
            "balatro-blindfold",
        )
        for (id in modIds) {
            val profile = VoxDeckGameControlsCatalog.resolve(gameId = id, gameName = null)
            assertTrue("Expected keyboardCommands for $id", profile.keyboardCommands.isNotEmpty())
            assertTrue("Expected activeGestures for $id", profile.activeGestures.isNotEmpty())
        }

        val steamStardew = VoxDeckGameControlsCatalog.resolve(gameId = "STEAM_413150", gameName = "Stardew Valley")
        assertTrue(steamStardew.profileSummary.contains("Stardew Access"))
        assertEquals(
            "stardew-valley-access",
            VoxDeckGameControlsCatalog.canonicalId(gameId = "STEAM_413150", gameName = "Stardew Valley"),
        )
    }

    @Test
    fun `resolveCatalogIdFromPath extracts catalog ids and ignores unrelated folders`() {
        assertEquals(
            "crazy-party",
            VoxDeckGameControlsCatalog.resolveCatalogIdFromPath("/data/user/0/app.voxdeck/files/VoxDeck/Audiogames/crazy-party"),
        )
        assertEquals(
            "fireemblem",
            VoxDeckGameControlsCatalog.resolveCatalogIdFromPath("/data/user/0/app.voxdeck/files/VoxDeck/JVPAGames/fireemblem/"),
        )
        assertNull(
            VoxDeckGameControlsCatalog.resolveCatalogIdFromPath("/storage/emulated/0/Games/MyCustomGame"),
        )
    }

    @Test
    fun `unknown custom game and sectionsForGame preserve global help sections`() {
        val fallback = VoxDeckGameControlsCatalog.resolve(
            gameId = "CUSTOM_GAME_12345",
            gameName = "My Homebrew Audio Game",
            installLocation = "/storage/emulated/0/Games/Homebrew",
        )
        assertEquals("My Homebrew Audio Game", fallback.gameTitle)
        assertTrue(fallback.keyboardCommands.isNotEmpty())
        assertTrue(fallback.activeGestures.isNotEmpty())

        val combined = VoxDeckHelpContent.sectionsForGame(fallback)
        assertTrue(combined[0].title.contains("Keyboard Commands"))
        assertTrue(combined[1].title.contains("Swipe & Tap Gestures"))
        assertEquals(
            VoxDeckHelpContent.sections.map { it.title },
            combined.takeLast(VoxDeckHelpContent.sections.size).map { it.title },
        )
    }
}

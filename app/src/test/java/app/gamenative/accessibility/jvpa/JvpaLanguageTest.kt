package app.gamenative.accessibility.jvpa

import app.gamenative.accessibility.agm.AudiogameCatalog
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JvpaLanguageTest {

    private fun loadLiveRecipes() = JvpaCatalog.parseLiveCatalogue(
        javaClass.getResourceAsStream("/jvpa/catalogue-live.json")!!
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() },
    )

    @Test
    fun converterPopulatesLanguagesFromUpstreamLanguesJeu() {
        val recipes = loadLiveRecipes()
        val monkey = recipes.first { it.id == "monkey" }
        assertEquals(listOf("fr"), monkey.languages)

        val ff = recipes.first { it.id == "ffcollection" }
        assertEquals(listOf("fr", "en", "es", "de", "it", "pt"), ff.languages)

        val sor = recipes.first { it.id == "sor" }
        assertEquals(16, sor.languages.size)
        assertTrue("en" in sor.languages)
        assertTrue("ja" in sor.languages)
        assertTrue("ro" in sor.languages)
    }

    @Test
    fun availableOptionsStartsWithAllLanguagesAndSortsSpecificLanguages() {
        val recipes = loadLiveRecipes()
        val options = JvpaLanguage.availableOptions(recipes)

        assertTrue(options.first().isAll)
        assertEquals("All languages", options.first().displayName)
        assertEquals(11, options.first().gameCount)

        val french = options.first { it.code == "fr" }
        assertEquals("French", french.displayName)
        assertEquals(11, french.gameCount)

        val english = options.first { it.code == "en" }
        assertEquals("English", english.displayName)
        assertEquals(10, english.gameCount)

        val specificNames = options.drop(1).map { it.displayName }
        assertEquals(specificNames.sortedBy { it.lowercase(Locale.ENGLISH) }, specificNames)
    }

    @Test
    fun filterRecipesMatchesUpstreamGameLanguageFiltering() {
        val recipes = loadLiveRecipes()

        assertEquals(11, JvpaLanguage.filterRecipes(recipes, "").size)
        assertEquals(11, JvpaLanguage.filterRecipes(recipes, "fr").size)

        val englishGames = JvpaLanguage.filterRecipes(recipes, "en")
        assertEquals(10, englishGames.size)
        assertFalse("French-only Monkey Island should be excluded for English", englishGames.any { it.id == "monkey" })

        val polishGames = JvpaLanguage.filterRecipes(recipes, "pl").map { it.id }.toSet()
        assertEquals(setOf("sor", "fireemblem", "pokemon", "digimon"), polishGames)
    }

    @Test
    fun resolveLaunchLanguageHonorsExplicitSelectionAndDeviceFallback() {
        // Explicit selection always wins, even if different from device locale.
        assertEquals(
            "en",
            JvpaLanguage.resolveLaunchLanguage(
                selectedCode = "en",
                gameLanguages = listOf("fr", "en"),
                deviceLocale = Locale.FRENCH,
            ),
        )
        assertEquals(
            "ja",
            JvpaLanguage.resolveLaunchLanguage(
                selectedCode = "JA",
                gameLanguages = listOf("fr", "en", "ja"),
                deviceLocale = Locale.US,
            ),
        )

        // "All languages" forwards the Android device language when the game supports it.
        assertEquals(
            "fr",
            JvpaLanguage.resolveLaunchLanguage(
                selectedCode = "",
                gameLanguages = listOf("fr", "en", "es"),
                deviceLocale = Locale.FRANCE,
            ),
        )
        assertEquals(
            "en",
            JvpaLanguage.resolveLaunchLanguage(
                selectedCode = "",
                gameLanguages = listOf("fr", "en"),
                deviceLocale = Locale.US,
            ),
        )

        // "All languages" leaves JVPA_LANGUE_JEU unset when the game does not support the device locale
        // (e.g. French-only Monkey Island on an English device).
        assertNull(
            JvpaLanguage.resolveLaunchLanguage(
                selectedCode = "",
                gameLanguages = listOf("fr"),
                deviceLocale = Locale.US,
            ),
        )
    }

    @Test
    fun formatGameLanguagesSummarizesSingleShortAndLongLists() {
        assertEquals("French only", JvpaLanguage.formatGameLanguages(listOf("fr")))
        assertEquals(
            "French, English, Spanish",
            JvpaLanguage.formatGameLanguages(listOf("fr", "en", "es")),
        )
        assertEquals(
            "16 languages",
            JvpaLanguage.formatGameLanguages(
                listOf("fr", "en", "es", "de", "it", "pt", "ru", "pl", "hr", "hi", "ro", "zh", "ja", "ko", "vi", "th"),
            ),
        )
    }

    @Test
    fun bundledAssetCarriesLanguagesForEveryGame() {
        val convertedJson = JvpaCatalogConverter.convert(
            javaClass.getResourceAsStream("/jvpa/catalogue-live.json")!!
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() },
        )
        val parsed = AudiogameCatalog.parseJson(convertedJson)
        assertTrue(parsed.all { it.languages.isNotEmpty() })

        val locs = JvpaCatalog.parseLocalizations(convertedJson)
        assertEquals(11, locs.size)
        val sorLoc = locs["sor"]!!
        assertTrue(sorLoc.resolveDescription("fr", "", Locale.US).contains("Mega Drive"))
        assertTrue(sorLoc.resolveDescription("en", "", Locale.FRANCE).contains("Mega Drive"))
        assertTrue(
            "Full What's New should not be truncated to 400 chars",
            sorLoc.resolveFullNews("en", Locale.US).length > 400,
        )

        val retroInfo = JvpaCatalog.parseRetroArchInfo(convertedJson)
        assertTrue(retroInfo.resolveFullNews("fr", Locale.US).contains("RetroArch"))
        assertTrue(retroInfo.resolveFullNews("en", Locale.FRANCE).length > 400)
    }
}

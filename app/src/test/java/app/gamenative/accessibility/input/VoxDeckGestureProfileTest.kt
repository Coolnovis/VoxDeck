package app.gamenative.accessibility.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoxDeckGestureProfileTest {

    @Test
    fun `every key in key catalog and built-in presets maps to a real XKeycode`() {
        for (choice in VoxDeckKeyCatalog.allKeys) {
            assertNotNull("Unknown XKeycode in catalog: ${choice.keycodeName}", GestureAction.resolveXKeycode(choice.keycodeName))
        }
        for (mod in VoxDeckKeyCatalog.modifiers) {
            assertNotNull("Unknown modifier XKeycode: ${mod.keycodeName}", GestureAction.resolveXKeycode(mod.keycodeName))
        }

        val profilesToCheck = listOf(VoxDeckBuiltInGesturePresets.factoryDefault) +
            VoxDeckBuiltInGesturePresets.presetEntries().map { it.profile }
        for (profile in profilesToCheck) {
            for ((_, action) in profile.bindings) {
                when (action) {
                    is GestureAction.KeyTap -> assertNotNull(
                        "Invalid key in preset: ${action.keycodeName}",
                        GestureAction.resolveXKeycode(action.keycodeName),
                    )
                    is GestureAction.KeyChord -> {
                        assertNotNull(
                            "Invalid chord key in preset: ${action.keycodeName}",
                            GestureAction.resolveXKeycode(action.keycodeName),
                        )
                        action.modifierNames.forEach { mod ->
                            assertNotNull(
                                "Invalid chord modifier in preset: $mod",
                                GestureAction.resolveXKeycode(mod),
                            )
                        }
                    }
                    is GestureAction.BuiltIn -> Unit
                }
            }
        }
    }

    @Test
    fun `three-tier resolution layers global, preset, and per-game override correctly`() {
        val baseConfig = VoxDeckGestureConfig(
            useBuiltInGamePresets = true,
            globalProfile = VoxDeckGestureProfile(
                swipeThresholdDp = 42,
                bindings = mapOf(
                    GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_G"),
                    GestureTrigger.SWIPE_2_UP to GestureAction.KeyTap("KEY_H"),
                ),
            ),
            perGameProfiles = mapOf(
                "crazy-party" to VoxDeckGestureProfile(
                    bindings = mapOf(
                        GestureTrigger.TAP_3 to GestureAction.KeyTap("KEY_T"),
                    ),
                ),
            ),
        )

        // Crazy Party: per-game override (TAP_3 -> T) wins over preset (R); preset (TAP_2 -> F)
        // wins over global (G); global (SWIPE_2_UP overwritten by Crazy Party's KEY_3? Wait:
        // Crazy Party preset defines SWIPE_2_UP -> KEY_3, while global SWIPE_2_UP -> KEY_H).
        val resolvedCrazy = VoxDeckBuiltInGesturePresets.resolve(baseConfig, "crazy-party")
        assertEquals(GestureAction.KeyTap("KEY_T"), resolvedCrazy.actionFor(GestureTrigger.TAP_3))
        assertEquals(GestureAction.KeyTap("KEY_F"), resolvedCrazy.actionFor(GestureTrigger.TAP_2))
        assertEquals(GestureAction.KeyTap("KEY_3"), resolvedCrazy.actionFor(GestureTrigger.SWIPE_2_UP))
        assertEquals(42, resolvedCrazy.swipeThresholdDp)
        assertTrue(resolvedCrazy.hasCustomGameOverride)

        // Unrelated custom game inherits Global profile + Factory Default
        val resolvedOther = VoxDeckBuiltInGesturePresets.resolve(baseConfig, "custom_game_other")
        assertEquals(GestureAction.KeyTap("KEY_G"), resolvedOther.actionFor(GestureTrigger.TAP_2))
        assertEquals(GestureAction.KeyTap("KEY_H"), resolvedOther.actionFor(GestureTrigger.SWIPE_2_UP))
        assertFalse(resolvedOther.hasCustomGameOverride)

        // Disabling built-in presets falls back to global + custom only
        val noPresetsConfig = baseConfig.copy(useBuiltInGamePresets = false)
        val resolvedCrazyNoPreset = VoxDeckBuiltInGesturePresets.resolve(noPresetsConfig, "crazy-party")
        assertEquals(GestureAction.KeyTap("KEY_G"), resolvedCrazyNoPreset.actionFor(GestureTrigger.TAP_2))
        assertEquals(GestureAction.KeyTap("KEY_T"), resolvedCrazyNoPreset.actionFor(GestureTrigger.TAP_3))
    }

    @Test
    fun `crazy party, audiodisc, and jvpa presets configure expected controls`() {
        val defaultConfig = VoxDeckGestureConfig()

        val crazy = VoxDeckBuiltInGesturePresets.resolve(defaultConfig, "crazy-party")
        assertEquals(GestureAction.KeyTap("KEY_F"), crazy.actionFor(GestureTrigger.TAP_2))
        assertEquals(GestureAction.KeyTap("KEY_R"), crazy.actionFor(GestureTrigger.TAP_3))
        assertEquals(GestureAction.KeyTap("KEY_1"), crazy.actionFor(GestureTrigger.SWIPE_2_LEFT))
        assertEquals(GestureAction.KeyTap("KEY_2"), crazy.actionFor(GestureTrigger.SWIPE_2_RIGHT))
        assertEquals(GestureAction.KeyTap("KEY_3"), crazy.actionFor(GestureTrigger.SWIPE_2_UP))
        assertEquals(GestureAction.KeyTap("KEY_4"), crazy.actionFor(GestureTrigger.SWIPE_2_DOWN))

        val audioDisc = VoxDeckBuiltInGesturePresets.resolve(defaultConfig, "audiodisc")
        assertTrue(audioDisc.actionFor(GestureTrigger.DOUBLE_TAP_1).isNone)
        assertEquals(0, audioDisc.doubleTapWindowMs)
        assertEquals(GestureAction.KeyTap("KEY_SPACE"), audioDisc.actionFor(GestureTrigger.TAP_1))

        val fireEmblem = VoxDeckBuiltInGesturePresets.resolve(defaultConfig, "fireemblem")
        assertEquals(VoxDeckPlayPadView.PadMode.JRPG_TACTILE, fireEmblem.padMode)
        assertEquals(GestureAction.KeyTap("KEY_X", holdWhileSwiped = true), fireEmblem.actionFor(GestureTrigger.JRPG_BOTTOM_LEFT))
        assertEquals(GestureAction.KeyTap("KEY_Z", holdWhileSwiped = true), fireEmblem.actionFor(GestureTrigger.JRPG_BOTTOM_RIGHT))
    }

    @Test
    fun `json codec round-trips global and per-game profiles and rejects malformed json`() {
        val original = VoxDeckGestureConfig(
            version = 1,
            useBuiltInGamePresets = false,
            globalProfile = VoxDeckGestureProfile(
                padModeOverride = VoxDeckPlayPadView.PadMode.ACCESSIBLE_BUTTONS.name,
                swipeThresholdDp = 44,
                doubleTapWindowMs = 180,
                hapticsEnabled = false,
                bindings = mapOf(
                    GestureTrigger.SWIPE_1_UP to GestureAction.KeyTap("KEY_W", holdWhileSwiped = true),
                    GestureTrigger.SWIPE_2_LEFT to GestureAction.KeyChord(listOf("KEY_CTRL_L", "KEY_SHIFT_L"), "KEY_TAB"),
                    GestureTrigger.TAP_4 to GestureAction.BuiltIn(BuiltInAction.READ_SCREEN_TEXT),
                ),
            ),
            perGameProfiles = mapOf(
                "crazy-party" to VoxDeckGestureProfile(
                    doubleTapWindowMs = 0,
                    bindings = mapOf(
                        GestureTrigger.DOUBLE_TAP_1 to GestureAction.BuiltIn(BuiltInAction.NONE),
                        GestureTrigger.TAP_2 to GestureAction.KeyTap("KEY_F"),
                    ),
                ),
            ),
        )

        val encoded = VoxDeckGestureConfigCodec.toJson(original)
        val decoded = VoxDeckGestureConfigCodec.fromJson(encoded)
        assertEquals(original, decoded)

        assertThrows(Exception::class.java) {
            VoxDeckGestureConfigCodec.fromJson("{not valid json")
        }
    }
}

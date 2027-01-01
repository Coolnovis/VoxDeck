package app.gamenative.accessibility.ui

/**
 * Controls profile for a specific game or game archetype, combining keyboard commands,
 * active Direct Touch / JRPG Tactile Pad swipe and tap gestures, and planned custom
 * gesture presets.
 */
data class VoxDeckGameControlsProfile(
    val gameTitle: String,
    val profileSummary: String,
    val recommendedPadMode: String,
    val keyboardCommands: List<VoxDeckHelpEntry>,
    val activeGestures: List<VoxDeckHelpEntry>,
    val plannedCustomGestures: List<VoxDeckHelpEntry> = emptyList(),
    val tipNote: String = "",
)

/**
 * Pure-Kotlin catalog mapping VoxDeck game IDs, install folders, Steam App IDs, and
 * normalized names to game-specific keyboard commands and touch gesture help.
 */
object VoxDeckGameControlsCatalog {

    private val catalogFolderRegex = Regex(
        "(?:^|/)VoxDeck/(?:Audiogames|JVPAGames)/([^/]+)(?:/.*)?$",
        RegexOption.IGNORE_CASE,
    )

    private val baseGesturePadEntries: List<VoxDeckHelpEntry> = listOf(
        VoxDeckHelpEntry("1-finger swipe Up / Down / Left / Right", "Arrow keys (hold finger to keep moving; flick to tap once)."),
        VoxDeckHelpEntry("1-finger single tap", "Enter."),
        VoxDeckHelpEntry("1-finger double tap", "Space."),
        VoxDeckHelpEntry("2-finger tap", "Escape."),
        VoxDeckHelpEntry("2-finger swipe Right / Left", "Tab / Shift + Tab."),
        VoxDeckHelpEntry("2-finger swipe Up / Down", "Page Up / Page Down."),
        VoxDeckHelpEntry("3-finger tap", "Repeat last spoken line."),
        VoxDeckHelpEntry("3-finger swipe Down", "Open VoxDeck Game Menu (switch pad mode, speech output, or exit)."),
        VoxDeckHelpEntry("3-finger swipe Up", "Open Type Text dialog for keyboard or Braille text entry."),
    )

    private val baseJrpgPadEntries: List<VoxDeckHelpEntry> = listOf(
        VoxDeckHelpEntry("Left half: touch and slide", "Virtual D-Pad (Up, Down, Left, Right Arrow keys; hold to keep moving)."),
        VoxDeckHelpEntry("Right half, bottom-left", "Enter (Confirm / retro button varies by game)."),
        VoxDeckHelpEntry("Right half, bottom-right", "Escape (Cancel / Back)."),
        VoxDeckHelpEntry("Right half, top-left", "Tab (Menu / next panel)."),
        VoxDeckHelpEntry("Right half, top-right", "Space (Action / hotkey)."),
        VoxDeckHelpEntry("Top bar: VoxDeck Menu / Type Text / Repeat Speech", "Always Explore by Touch; open VoxDeck Menu to switch modes."),
    )

    private val menuShortcutEntry = VoxDeckHelpEntry(
        input = "Shift + Escape (or hold Escape for 2 seconds)",
        action = "Open VoxDeck Game Menu (switch pad mode, change speech output, or exit game).",
    )

    private fun jvpaGestures(
        confirmDesc: String,
        cancelDesc: String,
        extraActionDesc: String,
        tabDesc: String,
        extraPlanned: List<VoxDeckHelpEntry> = emptyList(),
    ): List<VoxDeckHelpEntry> = listOf(
        VoxDeckHelpEntry("1-finger swipe Up / Down / Left / Right", "RetroArch D-Pad (Arrow keys; hold to walk or navigate)."),
        VoxDeckHelpEntry("1-finger single tap", "Enter ($confirmDesc)."),
        VoxDeckHelpEntry("1-finger double tap", "Space ($extraActionDesc)."),
        VoxDeckHelpEntry("2-finger tap", "Escape ($cancelDesc)."),
        VoxDeckHelpEntry("2-finger swipe Right / Left", "Tab / Shift + Tab ($tabDesc)."),
        VoxDeckHelpEntry("3-finger tap", "Repeat last spoken line."),
        VoxDeckHelpEntry("3-finger swipe Down", "Open VoxDeck Game Menu (switch to JRPG Tactile Pad or Physical Keyboard Only)."),
        VoxDeckHelpEntry("3-finger swipe Up", "Open Type Text dialog to send letters like X, Z, A, S, Q, W, or P."),
    ) + extraPlanned

    private fun retroArchBaseKeys(
        extraEntries: List<VoxDeckHelpEntry> = emptyList(),
    ): List<VoxDeckHelpEntry> = extraEntries + listOf(
        VoxDeckHelpEntry("Arrow keys", "Console D-Pad (move character or menu cursor)."),
        VoxDeckHelpEntry("X / Z", "RetroArch A (Confirm) / B (Cancel or Back)."),
        VoxDeckHelpEntry("A / S", "RetroArch Y / X buttons."),
        VoxDeckHelpEntry("Q / W", "RetroArch L / R shoulder buttons."),
        VoxDeckHelpEntry("Enter / Right Shift", "Start / Select."),
        VoxDeckHelpEntry("Shift + Up / Down Arrow", "Adjust JVPA screen-reader speech volume."),
        menuShortcutEntry,
    )

    private fun audioGameGesturesWithNotes(
        tap1Note: String = "Enter.",
        doubleTap1Note: String = "Space.",
        tap2Note: String = "Escape.",
    ): List<VoxDeckHelpEntry> = listOf(
        VoxDeckHelpEntry("1-finger swipe Up / Down / Left / Right", "Arrow keys (hold to keep moving; flick to tap once)."),
        VoxDeckHelpEntry("1-finger single tap", tap1Note),
        VoxDeckHelpEntry("1-finger double tap", doubleTap1Note),
        VoxDeckHelpEntry("2-finger tap", tap2Note),
        VoxDeckHelpEntry("2-finger swipe Right / Left", "Tab / Shift + Tab."),
        VoxDeckHelpEntry("2-finger swipe Up / Down", "Page Up / Page Down."),
        VoxDeckHelpEntry("3-finger tap", "Repeat last spoken line."),
        VoxDeckHelpEntry("3-finger swipe Down / Up", "Open VoxDeck Game Menu / Open Type Text dialog."),
    )

    private fun jvpaProfile(
        title: String,
        summary: String,
        extraKeys: List<VoxDeckHelpEntry> = emptyList(),
        confirmDesc: String = "launcher start & Start button",
        cancelDesc: String = "Escape",
        extraActionDesc: String = "Space",
        tabDesc: String = "switch fields in JVPA launcher",
        tip: String = "Recommended with a Bluetooth keyboard or controller. In the JVPA launcher, use Shift+Tab to reach the Game Language selector before the game list.",
        planned: List<VoxDeckHelpEntry> = listOf(
            VoxDeckHelpEntry("1-finger tap (planned JVPA preset)", "RetroArch A button (X key)."),
            VoxDeckHelpEntry("1-finger double tap (planned JVPA preset)", "RetroArch B button (Z key)."),
            VoxDeckHelpEntry("2-finger tap (planned JVPA preset)", "Start (Enter)."),
        ),
    ): VoxDeckGameControlsProfile = VoxDeckGameControlsProfile(
        gameTitle = title,
        profileSummary = summary,
        recommendedPadMode = "JRPG Tactile Pad or Physical Keyboard",
        keyboardCommands = retroArchBaseKeys(extraKeys),
        activeGestures = jvpaGestures(
            confirmDesc = confirmDesc,
            cancelDesc = cancelDesc,
            extraActionDesc = extraActionDesc,
            tabDesc = tabDesc,
        ),
        plannedCustomGestures = planned,
        tipNote = tip,
    )

    private fun ffPixelRemasterProfile(title: String, modName: String): VoxDeckGameControlsProfile =
        VoxDeckGameControlsProfile(
            gameTitle = title,
            profileSummary = "Turn-based RPG with $modName accessibility mod.",
            recommendedPadMode = "JRPG Tactile Pad",
            keyboardCommands = listOf(
                VoxDeckHelpEntry("Arrow keys / WASD", "Move on field and navigate battle, item, and magic menus."),
                VoxDeckHelpEntry("Enter", "Confirm, talk, open chests, and select battle commands."),
                VoxDeckHelpEntry("Escape / Backspace", "Cancel selection or open/close the main party menu."),
                VoxDeckHelpEntry("Tab / Shift + Tab", "Cycle targets, field navigation waypoints, or status categories (mod hotkeys)."),
                VoxDeckHelpEntry("M / F1–F4", "Open area map or trigger $modName pathfinding and readout hotkeys."),
                menuShortcutEntry,
            ),
            activeGestures = baseJrpgPadEntries + listOf(
                VoxDeckHelpEntry("Audio Game Gesture Pad alternative", "1-finger swipe = Arrows, 1-finger tap = Enter, 2-finger tap = Escape, 2-finger swipe Right/Left = Tab/Shift+Tab."),
            ),
            plannedCustomGestures = listOf(
                VoxDeckHelpEntry("2-finger swipe Up / Down", "Cycle field objects / pathfind to next point of interest."),
                VoxDeckHelpEntry("3-finger tap", "Repeat last spoken line."),
            ),
            tipNote = "Switch to JRPG Tactile Pad in VoxDeck Game Menu for thumb D-pad + Enter/Escape/Tab/Space controls.",
        )

    private val exactProfiles: Map<String, VoxDeckGameControlsProfile> by lazy {
        buildMap {
            // ── JVPA Games (9 packages) ───────────────────────────────────────
            put(
                "sor",
                jvpaProfile(
                    title = "Streets of Rage Collection",
                    summary = "Streets of Rage 1 & 2 (Mega Drive / Genesis) beat-'em-ups with JVPA sound radars, voice cues, and sound tutorial.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / C", "Mega Drive A (Punch/Attack), B (Jump), C (Special) in JVPA RetroArch."),
                        VoxDeckHelpEntry("Ctrl + T", "Open the Streets of Rage sound tutorial."),
                    ),
                    tip = "Import your Streets of Rage 1 (.gen) and Streets of Rage 2 (.md) ROMs via Import ROM into roms/.",
                ),
            )
            put(
                "sor1",
                jvpaProfile(
                    title = "Streets of Rage",
                    summary = "Mega Drive / Genesis beat-'em-up with JVPA RetroArch audio cues.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("X / Z / A", "Punch/Attack (A), Jump (B), Special Attack (Y) in RetroArch."),
                    ),
                    tip = "Import your Mega Drive ROM (.gen/.md/.bin) via Import ROM, then use Arrow keys + X/Z/A or a gamepad.",
                ),
            )
            put(
                "sor2",
                jvpaProfile(
                    title = "Streets of Rage 2",
                    summary = "Mega Drive / Genesis beat-'em-up with JVPA RetroArch audio cues.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("X / Z / A", "Attack (A), Jump (B), Special Attack (Y) in RetroArch."),
                    ),
                    tip = "Import your Mega Drive ROM (.md/.gen) via Import ROM before launching.",
                ),
            )
            put(
                "brucelee",
                jvpaProfile(
                    title = "Dragon: The Bruce Lee Story",
                    summary = "Super Nintendo side-scrolling action fighter with JVPA audio description.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("X / Z / A / S", "Kick, Punch, Guard/Jump, and Nunchaku bindings via RetroArch SNES layout."),
                    ),
                    tip = "Import your SNES .sfc/.smc ROM via Import ROM. JVPA applies its soft-patch automatically when recognized.",
                ),
            )
            put(
                "sf2turbo",
                jvpaProfile(
                    title = "Street Fighter II Turbo",
                    summary = "Super Nintendo fighting game with spatialized fight audio via JVPA RetroArch.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / A / S / Q / W", "Six-button SNES punches and kicks mapped to RetroArch B, A, Y, X, L, R."),
                    ),
                    tip = "Import your SNES Street Fighter II Turbo ROM via Import ROM. A Bluetooth keyboard or controller is best for 6-button combos.",
                ),
            )
            put(
                "fireemblem",
                jvpaProfile(
                    title = "Fire Emblem: The Sacred Stones",
                    summary = "Game Boy Advance tactical RPG with full JVPA speech for tiles, units, and story.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("X / Z", "Select unit or tile (GBA A) / Cancel or inspect range (GBA B)."),
                        VoxDeckHelpEntry("Q / W", "Previous / Next active unit (GBA L / R)."),
                        VoxDeckHelpEntry("Enter / Right Shift", "Start / Select."),
                    ),
                    planned = listOf(
                        VoxDeckHelpEntry("1-finger tap (planned preset)", "GBA A (X key)."),
                        VoxDeckHelpEntry("1-finger double tap (planned preset)", "GBA B (Z key)."),
                        VoxDeckHelpEntry("2-finger swipe Left / Right (planned preset)", "GBA L / R (Q / W) to cycle units."),
                    ),
                    tip = "Use JRPG Tactile Pad or a keyboard/gamepad. Import your .gba ROM via Import ROM first.",
                ),
            )
            put(
                "pokemon",
                jvpaProfile(
                    title = "Pokémon Collection",
                    summary = "GB, GBC, GBA, and DS Pokémon games made blind-accessible by JVPA RetroArch scripts.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("X / Z", "Confirm / Talk (A) and Cancel / Run (B)."),
                        VoxDeckHelpEntry("Enter", "Open in-game Start menu (Bag, Pokémon, Save)."),
                        VoxDeckHelpEntry("Right Shift", "Select (registered key item)."),
                    ),
                    tip = "Import your .gb, .gbc, .gba, or .nds ROMs via Import ROM; VoxDeck routes them into roms/gb, roms/gba, or roms/nds automatically.",
                ),
            )
            put(
                "ffcollection",
                jvpaProfile(
                    title = "Final Fantasy Collection",
                    summary = "Final Fantasy I–X across PSP, GBA, PS1, and PS2 with JVPA radar, pathfinding, and audio description.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("P", "JVPA pathfinding/radar hotkey (leads toward destinations/objectives where supported)."),
                        VoxDeckHelpEntry("X / Z", "Confirm (A / Cross) and Cancel (B / Circle)."),
                        VoxDeckHelpEntry("A / S / Q / W", "Triangle/Square (Y/X) and L/R shoulder buttons."),
                    ),
                    planned = listOf(
                        VoxDeckHelpEntry("3-finger swipe Right (planned preset)", "P (JVPA pathfinding / radar)."),
                        VoxDeckHelpEntry("1-finger tap / double tap (planned preset)", "Confirm (X) / Cancel (Z)."),
                    ),
                    tip = "Supports PSP (.iso/.cso/.pbp), GBA (.gba for FF V & VI Advance), PS1 (.bin/.cue/.chd/.m3u), and PS2 (.iso/.chd for FF X) via Import ROM.",
                ),
            )
            put(
                "dragonball",
                jvpaProfile(
                    title = "Dragon Ball Collection",
                    summary = "SNES Dragon Ball Z (Super Butōden 1 & 2, Hyper Dimension) and PS1 Dragon Ball: Final Bout with JVPA translated story narration and spatial fight audio.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / A / S / Q / W", "SNES / PS1 face and shoulder buttons in RetroArch for attacks, ki blasts, and dashing."),
                    ),
                    tip = "Import Japanese Super Butouden / Hyper Dimension .sfc ROMs and/or PS1 Final Bout (.bin/.cue/.chd/.iso) via Import ROM.",
                ),
            )
            put(
                "tekken",
                jvpaProfile(
                    title = "Tekken Collection",
                    summary = "Tekken 2 & Tekken 3 (PS1 USA) with JVPA spatial fight sounds, move list speech, Tekken Force sound radar, and described movies.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / A / S", "PS1 Cross, Circle, Square, Triangle punch/kick face buttons in RetroArch."),
                        VoxDeckHelpEntry("Q / W", "PS1 L1 / R1 shoulder throws and tag/sidestep bindings."),
                    ),
                    tip = "Place or import your USA PS1 Tekken 2 (SLUS-00213) and Tekken 3 (SLUS-00402) disc images into roms/.",
                ),
            )
            put(
                "monkey",
                jvpaProfile(
                    title = "Monkey Island Collection",
                    summary = "Escape from Monkey Island (PS2 French) adventure with JVPA screen reader speech, footsteps, and place descriptions.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("D", "Speak the name and description of the current place."),
                        VoxDeckHelpEntry("Z / X / A / S", "PS2 Cross, Circle, Square, Triangle actions in RetroArch."),
                    ),
                    tip = "Requires the updated JVPA RetroArch (controller stick support). Import your PS2 disc (.iso/.chd) into roms/ and BIOS via the launcher.",
                ),
            )
            put(
                "r2r",
                jvpaProfile(
                    title = "Ready 2 Rumble",
                    summary = "Ready 2 Rumble Boxing: Round 2 (PS2 USA) with JVPA menu/boxer speech, spatial punches, and described movies.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / A / S", "PS2 Cross, Circle, Square, Triangle punches and taunt in RetroArch."),
                        VoxDeckHelpEntry("Q / W", "PS2 L1 / R1 guard and dodge bindings."),
                    ),
                    tip = "Import your USA PS2 Ready 2 Rumble Round 2 disc (.iso/.chd) into roms/ and PS2 BIOS via the launcher.",
                ),
            )
            put(
                "digimon",
                jvpaProfile(
                    title = "Digimon Collection",
                    summary = "Digimon Rumble Arena (PS1 USA) arena fighter with JVPA spatial opponent/platform/item audio cues and spoken health/gauge.",
                    extraKeys = listOf(
                        VoxDeckHelpEntry("Z / X / A / S", "PS1 Cross, Circle, Square, Triangle attacks, jump, and special moves in RetroArch."),
                        VoxDeckHelpEntry("Q / W", "PS1 L1 / R1 guard and digivolution bindings."),
                    ),
                    tip = "Import your USA PS1 Digimon Rumble Arena disc (.bin/.cue/.chd/.iso) into roms/ and PS1 BIOS via the launcher.",
                ),
            )

            // ── Audiogame Manager Flagships ───────────────────────────────────
            put(
                "crazy-party",
                VoxDeckGameControlsProfile(
                    gameTitle = "Crazy Party",
                    profileSummary = "Multi-minigame audio party & card battler with native Tolk/NVDA speech.",
                    recommendedPadMode = "Audio Game Gesture Pad + Bluetooth Keyboard",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Arrow keys", "Navigate menus, board squares, cards, and minigame lanes."),
                        VoxDeckHelpEntry("Enter / Space", "Confirm menu item / primary action."),
                        VoxDeckHelpEntry("F", "Skip/flip/card info or battle action depending on mode."),
                        VoxDeckHelpEntry("R", "Repeat last message or roll/draw action."),
                        VoxDeckHelpEntry("1–9 number keys", "Quick-select cards, hand slots, or minigame choices."),
                        VoxDeckHelpEntry("Escape", "Back / pause menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(
                        tap1Note = "Enter (confirm menu / start).",
                        doubleTap1Note = "Space (minigame / primary action).",
                        tap2Note = "Escape (back / pause).",
                    ),
                    plannedCustomGestures = listOf(
                        VoxDeckHelpEntry("2-finger tap (planned Crazy Party preset)", "F key."),
                        VoxDeckHelpEntry("3-finger tap (planned Crazy Party preset)", "R key."),
                        VoxDeckHelpEntry("2-finger swipes Left / Right / Up / Down", "Number keys 1 / 2 / 3 / 4."),
                    ),
                    tipNote = "Use Type Text (3-finger swipe Up) or a Bluetooth keyboard when you need F, R, or number keys 1–9.",
                ),
            )
            put(
                "audiodisc",
                VoxDeckGameControlsProfile(
                    gameTitle = "AudioDisc",
                    profileSummary = "Fast-paced audio frisbee/disc arcade game.",
                    recommendedPadMode = "Audio Game Gesture Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Left / Right Arrow", "Move left or right to line up and catch the disc."),
                        VoxDeckHelpEntry("Up / Down Arrow", "Navigate menus and aim throw direction."),
                        VoxDeckHelpEntry("Space / Enter", "Throw disc or confirm menu choice."),
                        VoxDeckHelpEntry("Escape", "Pause or exit back to menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(
                        tap1Note = "Enter (menu confirm / throw).",
                        doubleTap1Note = "Space (throw / catch action).",
                        tap2Note = "Escape (pause / back).",
                    ),
                    plannedCustomGestures = listOf(
                        VoxDeckHelpEntry("1-finger single tap (zero-delay preset)", "Space with double-tap disabled so throws have 0 ms delay."),
                    ),
                ),
            )
            val manamonProfile = VoxDeckGameControlsProfile(
                gameTitle = "Manamon / Manamon 2",
                profileSummary = "Creature-collecting audio RPG (SAPI 5 / speech bridge).",
                recommendedPadMode = "Audio Game Gesture Pad or JRPG Tactile Pad",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Arrow keys", "Walk in 4 directions and browse battle/item/party menus."),
                    VoxDeckHelpEntry("Enter", "Interact with NPCs/objects and confirm choices."),
                    VoxDeckHelpEntry("Space", "Advance dialogue or secondary action."),
                    VoxDeckHelpEntry("M / I / C / S", "Open Map, Inventory, Check coordinates, or Status/Save shortcuts."),
                    VoxDeckHelpEntry("R", "Repeat last spoken line."),
                    VoxDeckHelpEntry("Escape", "Back / open game menu."),
                    menuShortcutEntry,
                ),
                activeGestures = audioGameGesturesWithNotes(),
                plannedCustomGestures = listOf(
                    VoxDeckHelpEntry("2-finger swipe Up / Down", "M (Map) / I (Inventory)."),
                    VoxDeckHelpEntry("2-finger swipe Right / Left", "C (Coordinates) / S (Status)."),
                ),
            )
            put("manamon", manamonProfile.copy(gameTitle = "Manamon"))
            put("manamon-2", manamonProfile.copy(gameTitle = "Manamon 2"))

            val swampProfile = VoxDeckGameControlsProfile(
                gameTitle = "Swamp",
                profileSummary = "Real-time first-person zombie survival audio shooter.",
                recommendedPadMode = "Audio Game Gesture Pad + Bluetooth Keyboard",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("W / A / S / D or Arrow keys", "Move and turn in 3D space; Shift to run."),
                    VoxDeckHelpEntry("Space", "Fire equipped weapon."),
                    VoxDeckHelpEntry("R", "Reload weapon."),
                    VoxDeckHelpEntry("1–9 / F / H / C", "Switch weapons, check Facing/Scanner, Health, or Coordinates."),
                    VoxDeckHelpEntry("Tab", "Enable NVDA speech at startup in Swamp 2 or cycle targets."),
                    VoxDeckHelpEntry("Escape", "Pause / exit menu."),
                    menuShortcutEntry,
                ),
                activeGestures = audioGameGesturesWithNotes(
                    tap1Note = "Enter (confirm menu).",
                    doubleTap1Note = "Space (fire weapon).",
                    tap2Note = "Escape (pause menu).",
                ),
                plannedCustomGestures = listOf(
                    VoxDeckHelpEntry("1-finger tap (planned FPS preset)", "Space (fire with zero double-tap delay)."),
                    VoxDeckHelpEntry("2-finger tap (planned FPS preset)", "R (reload)."),
                    VoxDeckHelpEntry("2-finger swipe Up / Down", "F (facing/scanner) / H (health)."),
                ),
                tipNote = "For Swamp 2: press Tab (2-finger swipe Right) immediately after launching to turn on NVDA speech.",
            )
            put("swamp", swampProfile)
            put("swamp2", swampProfile.copy(gameTitle = "Swamp 2"))

            put(
                "rhythm-rage",
                VoxDeckGameControlsProfile(
                    gameTitle = "Rhythm Rage",
                    profileSummary = "Audio rhythm game with directional beat cues and NVDA/Tolk speech.",
                    recommendedPadMode = "Audio Game Gesture Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Up / Down / Left / Right Arrow", "Hit incoming rhythm beats and navigate song menus."),
                        VoxDeckHelpEntry("Enter / Space", "Confirm song / start stage."),
                        VoxDeckHelpEntry("Escape", "Pause or return to menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(),
                    plannedCustomGestures = listOf(
                        VoxDeckHelpEntry("1-finger quick flicks (zero-hold preset)", "Instant directional tap for rhythm timing."),
                    ),
                ),
            )

            val brawlerKeys = listOf(
                VoxDeckHelpEntry("Left / Right Arrow", "Walk or run left and right."),
                VoxDeckHelpEntry("Up / Down Arrow", "Jump / crouch or navigate menus."),
                VoxDeckHelpEntry("Space / Enter / Ctrl", "Attack, confirm, or perform special move."),
                VoxDeckHelpEntry("Escape", "Pause or back."),
                menuShortcutEntry,
            )
            put(
                "executioner-s-rage",
                VoxDeckGameControlsProfile(
                    gameTitle = "Executioner's Rage",
                    profileSummary = "Side-scrolling audio action beat-'em-up.",
                    recommendedPadMode = "JRPG Tactile Pad or Gesture Pad",
                    keyboardCommands = brawlerKeys,
                    activeGestures = audioGameGesturesWithNotes(),
                ),
            )
            put(
                "bloodshed",
                VoxDeckGameControlsProfile(
                    gameTitle = "Bloodshed",
                    profileSummary = "Fast-paced audio arena combat game.",
                    recommendedPadMode = "JRPG Tactile Pad or Gesture Pad",
                    keyboardCommands = brawlerKeys,
                    activeGestures = audioGameGesturesWithNotes(),
                ),
            )

            val racingProfile = VoxDeckGameControlsProfile(
                gameTitle = "Top Speed",
                profileSummary = "High-speed audio racing simulator.",
                recommendedPadMode = "JRPG Tactile Pad or Physical Keyboard",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Left / Right Arrow", "Steer left or right on the track."),
                    VoxDeckHelpEntry("Up / Down Arrow", "Accelerate / Brake."),
                    VoxDeckHelpEntry("Q / A or Page Up / Page Down", "Shift gears up / down (manual transmission)."),
                    VoxDeckHelpEntry("Space / Enter", "Horn / confirm menu selection."),
                    VoxDeckHelpEntry("Escape", "Pause / back."),
                    menuShortcutEntry,
                ),
                activeGestures = baseJrpgPadEntries,
                tipNote = "Use JRPG Tactile Pad so your left thumb can hold steering directions continuously while your right thumb taps actions.",
            )
            put("top-speed-2", racingProfile.copy(gameTitle = "Top Speed 2"))
            put("top-speed-3", racingProfile.copy(gameTitle = "Top Speed 3"))
            put("light-cars", racingProfile.copy(gameTitle = "Light Cars"))

            put(
                "bop-it-emulator",
                VoxDeckGameControlsProfile(
                    gameTitle = "Bop It Emulator",
                    profileSummary = "Quick-reflex audio command game.",
                    recommendedPadMode = "Audio Game Gesture Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Space", "Bop It!"),
                        VoxDeckHelpEntry("Up / Down / Left / Right Arrow", "Twist It / Pull It / Flick It / Spin It commands and menu navigation."),
                        VoxDeckHelpEntry("Enter / Escape", "Start / Exit."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(
                        tap1Note = "Enter.",
                        doubleTap1Note = "Space (Bop It).",
                        tap2Note = "Escape.",
                    ),
                    plannedCustomGestures = listOf(
                        VoxDeckHelpEntry("1-finger single tap (reflex preset)", "Space (Bop It) with 0 ms double-tap delay."),
                    ),
                ),
            )

            put(
                "a-hero-s-call",
                VoxDeckGameControlsProfile(
                    gameTitle = "A Hero's Call",
                    profileSummary = "Accessible voiced fantasy RPG with tile movement, exploration, and combat.",
                    recommendedPadMode = "Audio Game Gesture Pad + Bluetooth Keyboard",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Arrow keys", "Move in 4 directions or browse menus."),
                        VoxDeckHelpEntry("Enter / Space", "Interact, talk, attack, or select menu item."),
                        VoxDeckHelpEntry("Tab / Shift + Tab", "Cycle nearby objects, quests, or UI panels."),
                        VoxDeckHelpEntry("I / C / M", "Inventory, Character sheet, and Map/Journal shortcuts."),
                        VoxDeckHelpEntry("Escape", "Pause / cancel."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(),
                ),
            )

            put(
                "shadow-line",
                VoxDeckGameControlsProfile(
                    gameTitle = "Shadow Line",
                    profileSummary = "Audio action RPG with NVDA/Tolk support.",
                    recommendedPadMode = "Audio Game Gesture Pad + Bluetooth Keyboard",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Arrow keys", "Move and browse menus."),
                        VoxDeckHelpEntry("Enter / Space", "Confirm, interact, or attack."),
                        VoxDeckHelpEntry("Escape", "Cancel / open menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(),
                    tipNote = "First launch starts in Japanese: open Options (Enter), press Down 5 times + Enter, Down 1 time + Enter, Up 2 times + Enter to switch to English.",
                ),
            )

            // ── Accessibility Modded PC Games (10 recipes) ────────────────────
            put("ff1-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY (Pixel Remaster)", "FFPRCore Screen Reader"))
            put("ff2-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY II (Pixel Remaster)", "FFPRCore Screen Reader"))
            put("ff3-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY III (Pixel Remaster)", "FFPRCore Screen Reader"))
            put("ff4-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY IV (Pixel Remaster)", "FFPRCore Screen Reader"))
            put("ff5-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY V (Pixel Remaster)", "FFPRCore Screen Reader"))
            put("ff6-pixel-remaster-sr", ffPixelRemasterProfile("FINAL FANTASY VI (Pixel Remaster)", "FF6 Screen Reader"))
            put(
                "persona-4-golden-access",
                VoxDeckGameControlsProfile(
                    gameTitle = "Persona 4 Golden",
                    profileSummary = "JRPG with Persona 4 Golden Access mod (UIA / Prism speech bridge).",
                    recommendedPadMode = "JRPG Tactile Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Arrow keys / WASD", "Move character and navigate battle/social menus."),
                        VoxDeckHelpEntry("Enter", "Confirm / advance dialogue."),
                        VoxDeckHelpEntry("Escape / Backspace", "Cancel / open main camp menu."),
                        VoxDeckHelpEntry("Tab / Shift + Tab", "Cycle party status, targets, or mod readout panels."),
                        menuShortcutEntry,
                    ),
                    activeGestures = baseJrpgPadEntries,
                ),
            )
            put(
                "slay-the-spire-say-the-spire",
                VoxDeckGameControlsProfile(
                    gameTitle = "Slay the Spire",
                    profileSummary = "Deckbuilding roguelike with Say the Spire accessibility mod.",
                    recommendedPadMode = "Audio Game Gesture Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Arrow keys", "Browse hand cards, enemies, relics, map nodes, and rewards."),
                        VoxDeckHelpEntry("Enter / Space", "Play selected card or confirm choice."),
                        VoxDeckHelpEntry("E", "End turn."),
                        VoxDeckHelpEntry("M / D / S / X", "Inspect Map, Draw pile, Discard pile, or Exhaust pile."),
                        VoxDeckHelpEntry("Tab / Shift + Tab", "Switch UI focus sections (hand, monsters, player, potions)."),
                        VoxDeckHelpEntry("Escape", "Cancel target selection or open pause menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(),
                    plannedCustomGestures = listOf(
                        VoxDeckHelpEntry("2-finger swipe Right (planned mod preset)", "E (End Turn)."),
                        VoxDeckHelpEntry("2-finger swipe Up / Down", "M (Map) / D (Draw Pile)."),
                    ),
                ),
            )
            put(
                "stardew-valley-access",
                VoxDeckGameControlsProfile(
                    gameTitle = "Stardew Valley",
                    profileSummary = "Farming & life RPG with Stardew Access mod.",
                    recommendedPadMode = "JRPG Tactile Pad or Physical Keyboard",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("W / A / S / D or Arrow keys", "Move farmer and browse inventory/menus."),
                        VoxDeckHelpEntry("C / Space", "Use equipped tool or weapon."),
                        VoxDeckHelpEntry("X / Enter", "Interact, talk, harvest, or confirm."),
                        VoxDeckHelpEntry("E / Escape", "Open inventory / pause menu."),
                        VoxDeckHelpEntry("1–0 / Tab", "Select toolbar slot or cycle toolbar rows."),
                        VoxDeckHelpEntry("F1–F4 / Tile Viewer keys", "Stardew Access scanner, radar, and coordinate readout."),
                        menuShortcutEntry,
                    ),
                    activeGestures = baseJrpgPadEntries,
                ),
            )
            put(
                "balatro-blindfold",
                VoxDeckGameControlsProfile(
                    gameTitle = "Balatro",
                    profileSummary = "Poker roguelike with Blindfold accessibility mod.",
                    recommendedPadMode = "Audio Game Gesture Pad",
                    keyboardCommands = listOf(
                        VoxDeckHelpEntry("Left / Right / Up / Down Arrow", "Navigate hand cards, Jokers, shop items, and action buttons."),
                        VoxDeckHelpEntry("Space / Enter", "Select card, play hand, discard, or buy item."),
                        VoxDeckHelpEntry("Tab / Shift + Tab", "Cycle between hand, Jokers, blind info, and deck."),
                        VoxDeckHelpEntry("Escape", "Back / pause menu."),
                        menuShortcutEntry,
                    ),
                    activeGestures = audioGameGesturesWithNotes(),
                ),
            )
        }
    }

    private val steamAppIdAliases: Map<String, String> = mapOf(
        "1173770" to "ff1-pixel-remaster-sr",
        "1173780" to "ff2-pixel-remaster-sr",
        "1173790" to "ff3-pixel-remaster-sr",
        "1173800" to "ff4-pixel-remaster-sr",
        "1173810" to "ff5-pixel-remaster-sr",
        "1173820" to "ff6-pixel-remaster-sr",
        "1113000" to "persona-4-golden-access",
        "646570" to "slay-the-spire-say-the-spire",
        "413150" to "stardew-valley-access",
        "2379780" to "balatro-blindfold",
    )

    private val normalizedNameAliases: Map<String, String> = mapOf(
        "streetsofrage" to "sor1",
        "streetsofrage2" to "sor2",
        "dragonthebruceleestory" to "brucelee",
        "streetfighteriiturbo" to "sf2turbo",
        "fireemblemthesacredstones" to "fireemblem",
        "pokemoncollection" to "pokemon",
        "pokémoncollection" to "pokemon",
        "finalfantasycollection" to "ffcollection",
        "dragonballcollection" to "dragonball",
        "tekkencollection" to "tekken",
        "crazyparty" to "crazy-party",
        "audiodisc" to "audiodisc",
        "manamon" to "manamon",
        "manamon2" to "manamon-2",
        "swamp" to "swamp",
        "swamp2" to "swamp2",
        "rhythmrage" to "rhythm-rage",
        "executionersrage" to "executioner-s-rage",
        "bloodshed" to "bloodshed",
        "topspeed2" to "top-speed-2",
        "topspeed3" to "top-speed-3",
        "lightcars" to "light-cars",
        "bopitemulator" to "bop-it-emulator",
        "aheroscall" to "a-hero-s-call",
        "shadowline" to "shadow-line",
        "finalfantasypixelremaster" to "ff1-pixel-remaster-sr",
        "finalfantasyiipixelremaster" to "ff2-pixel-remaster-sr",
        "finalfantasyiiipixelremaster" to "ff3-pixel-remaster-sr",
        "finalfantasyivpixelremaster" to "ff4-pixel-remaster-sr",
        "finalfantasyvpixelremaster" to "ff5-pixel-remaster-sr",
        "finalfantasyvipixelremaster" to "ff6-pixel-remaster-sr",
        "persona4golden" to "persona-4-golden-access",
        "slaythespire" to "slay-the-spire-say-the-spire",
        "stardewvalley" to "stardew-valley-access",
        "balatro" to "balatro-blindfold",
    )

    /**
     * Extracts the catalog recipe ID from an installed VoxDeck folder path such as
     * `.../VoxDeck/Audiogames/crazy-party` or `.../VoxDeck/JVPAGames/fireemblem`.
     */
    fun resolveCatalogIdFromPath(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val normalized = path.replace('\\', '/').trimEnd('/')
        val match = catalogFolderRegex.find(normalized) ?: return null
        return match.groupValues[1].trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Resolves a canonical, stable game key for per-game gesture profiles and control lookups
     * across AGM/JVPA/Mod tabs, My Library (`CUSTOM_GAME_*` / `STEAM_*`), and in-game containers.
     */
    fun canonicalId(
        gameId: String?,
        gameName: String? = null,
        installLocation: String? = null,
    ): String? {
        val folderCatalogId = resolveCatalogIdFromPath(installLocation)?.lowercase()
        if (folderCatalogId != null) return folderCatalogId

        val rawId = gameId?.trim().orEmpty()
        val strippedSteamId = rawId.removePrefix("STEAM_").trim()
        steamAppIdAliases[strippedSteamId]?.let { return it }

        val rawLower = rawId.lowercase()
        if (rawLower.isNotEmpty() && exactProfiles.containsKey(rawLower)) {
            return rawLower
        }

        val normName = normalizeKey(gameName.orEmpty())
        if (normName.isNotEmpty()) {
            normalizedNameAliases[normName]?.let { return it }
        }

        if (rawLower.isNotEmpty()) return rawLower
        return normName.takeIf { it.isNotEmpty() }?.let { "game-$it" }
    }

    /**
     * Resolves a tailored controls & gestures profile for [gameId] / [gameName] / [installLocation],
     * falling back cleanly to archetype-level or general audio-game controls.
     */
    fun resolve(
        gameId: String?,
        gameName: String?,
        gameSourceLabel: String? = null,
        installLocation: String? = null,
    ): VoxDeckGameControlsProfile {
        val rawId = gameId?.trim().orEmpty()
        val folderCatalogId = resolveCatalogIdFromPath(installLocation)
        val strippedSteamId = rawId.removePrefix("STEAM_").trim()
        val title = gameName?.trim()?.takeIf { it.isNotEmpty() } ?: rawId.ifEmpty { "Game" }
        val normName = normalizeKey(title)

        val directMatchKey = sequenceOf(
            folderCatalogId?.lowercase(),
            rawId.lowercase().takeIf { it.isNotEmpty() },
            steamAppIdAliases[strippedSteamId],
            normalizedNameAliases[normName],
        ).firstOrNull { key -> key != null && exactProfiles.containsKey(key) }

        if (directMatchKey != null) {
            return exactProfiles.getValue(directMatchKey).let { profile ->
                if (gameName.isNullOrBlank()) profile else profile.copy(gameTitle = title)
            }
        }

        val idLower = (folderCatalogId ?: rawId).lowercase()
        val sourceLower = gameSourceLabel?.lowercase().orEmpty()

        return when {
            idLower.startsWith("bg-") -> VoxDeckGameControlsProfile(
                gameTitle = title,
                profileSummary = "Turn-based card, board, or word audio game (Blind Gamers / BSPC style).",
                recommendedPadMode = "Audio Game Gesture Pad",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Arrow keys", "Browse menus, board spaces, or cards in hand."),
                    VoxDeckHelpEntry("Enter / Space", "Select card, roll, move, or confirm."),
                    VoxDeckHelpEntry("S / R / H", "Common shortcuts for Score, Repeat last message, and Help."),
                    VoxDeckHelpEntry("A–Z typing", "Enter words or guesses (use 3-finger swipe Up for Type Text)."),
                    VoxDeckHelpEntry("Escape", "Pause or exit."),
                    menuShortcutEntry,
                ),
                activeGestures = audioGameGesturesWithNotes(),
                plannedCustomGestures = listOf(
                    VoxDeckHelpEntry("2-finger swipe Up / Down", "S (Score/Status) / R (Repeat)."),
                ),
            )

            idLower.startsWith("esp-pinball") -> VoxDeckGameControlsProfile(
                gameTitle = title,
                profileSummary = "Audio pinball simulation.",
                recommendedPadMode = "JRPG Tactile Pad or Physical Keyboard",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Left Shift / Right Shift", "Left and Right flippers."),
                    VoxDeckHelpEntry("Space / Enter", "Launch ball (plunger) or confirm menus."),
                    VoxDeckHelpEntry("Up / Left / Right Arrow", "Nudge table or navigate menus."),
                    VoxDeckHelpEntry("Escape", "Pause / exit."),
                    menuShortcutEntry,
                ),
                activeGestures = baseJrpgPadEntries,
                plannedCustomGestures = listOf(
                    VoxDeckHelpEntry("Split screen flippers (planned pinball preset)", "Left half hold = Left Shift, right half hold = Right Shift."),
                ),
            )

            sourceLower.contains("web") -> VoxDeckGameControlsProfile(
                gameTitle = title,
                profileSummary = "Browser-based audio game inside VoxDeck Web View (with Web Speech bridge).",
                recommendedPadMode = "Explore by Touch + Keyboard",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Tab / Shift + Tab", "Move between buttons, links, and game regions."),
                    VoxDeckHelpEntry("Arrow keys", "Navigate game controls, menus, or custom ARIA widgets."),
                    VoxDeckHelpEntry("Enter / Space", "Activate the focused control or button."),
                    VoxDeckHelpEntry("Back / Escape", "Go back or close the Web View."),
                ),
                activeGestures = listOf(
                    VoxDeckHelpEntry("Standard screen reader Explore by Touch", "Swipe Left/Right to move through page controls; double-tap to activate."),
                    VoxDeckHelpEntry("Top bar: Reload / Browser / Close", "Reload page, open in external browser, or close."),
                ),
            )

            sourceLower.contains("linux") -> VoxDeckGameControlsProfile(
                gameTitle = title,
                profileSummary = "Native Linux, Python, or MUD game routed through VoxDeck Speech Dispatcher.",
                recommendedPadMode = "Physical Keyboard or Console Input",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Arrow keys / Enter / Space", "Navigate game menus and interact (native/Python games)."),
                    VoxDeckHelpEntry("Send command box (MUD / Console games)", "Type text commands and press Send to submit."),
                    VoxDeckHelpEntry("Escape / Stop Game", "Close or terminate the active Linux game session."),
                ),
                activeGestures = listOf(
                    VoxDeckHelpEntry("Standard Explore by Touch", "Browse console output lines and use the Send command field for MUD/text games."),
                ),
            )

            else -> VoxDeckGameControlsProfile(
                gameTitle = title,
                profileSummary = "Windows audio game or PC title running in VoxDeck.",
                recommendedPadMode = "Audio Game Gesture Pad",
                keyboardCommands = listOf(
                    VoxDeckHelpEntry("Arrow keys", "Navigate menus and move in-game."),
                    VoxDeckHelpEntry("Enter / Space", "Confirm, talk, or trigger primary action."),
                    VoxDeckHelpEntry("Tab / Shift + Tab", "Cycle UI controls, windows, or targets."),
                    VoxDeckHelpEntry("Page Up / Page Down", "Scroll lists or switch pages."),
                    VoxDeckHelpEntry("Escape", "Back / in-game pause menu."),
                    menuShortcutEntry,
                ),
                activeGestures = baseGesturePadEntries,
            )
        }
    }

    private fun normalizeKey(raw: String): String =
        raw.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
}

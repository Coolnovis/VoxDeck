package app.gamenative.accessibility.jvpa

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.gamenative.PrefManager
import app.gamenative.accessibility.agm.AudiogameInstallController
import app.gamenative.accessibility.agm.AudiogameRecipe
import app.gamenative.accessibility.agm.GameInstallState
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter
import kotlinx.coroutines.launch

/**
 * The JVPA submenu.
 *
 * The accessible home screen organizes everything as top-level tabs with
 * drill-in from there, so the JVPA tab now opens this landing page instead of
 * dropping the user straight into the full catalog: "Browse and Install
 * Games" leads to the catalog (the previous tab content, unchanged), and
 * "Import ROMs from a Folder" leads to the same catalog with the ROM folder
 * picker already open. Section state lives here so the home screen wiring is
 * unchanged apart from which composable the JVPA tab calls.
 *
 * Opening the submenu is also the catalog refresh and update-check trigger:
 * the fetch runs lazily in the background (see [JvpaCatalog.refresh]) and swaps
 * the game list in place when it succeeds, then checks installed games and
 * RetroArch for updates via lightweight HTTP HEAD probes.
 */
@Composable
fun JvpaSubmenuScreen(
    onGameInstalled: (installedPath: String) -> Unit,
    onGameUninstalled: () -> Unit = {},
    onPlayInstalledGame: (installedPath: String) -> Unit = {},
    onAddManualFolder: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var section by rememberSaveable { mutableStateOf("home") }
    var pendingFolderImport by remember { mutableStateOf(false) }
    var recipes by remember { mutableStateOf(JvpaCatalog.load(context)) }
    var catalogUpdated by remember { mutableStateOf(false) }
    var selectedLanguage by remember { mutableStateOf(PrefManager.jvpaGameLanguage) }
    var updateSummary by remember { mutableStateOf<JvpaUpdateCheckSummary?>(null) }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var homeStatusMessage by remember { mutableStateOf("") }
    var showSoundSettings by remember { mutableStateOf(false) }
    var whatsNewTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun updateSelectedLanguage(code: String) {
        val norm = JvpaLanguage.normalizeCode(code)
        selectedLanguage = norm
        PrefManager.jvpaGameLanguage = norm
    }

    val installState by AudiogameInstallController.state.collectAsState()
    val anyInstallRunning = installState is GameInstallState.Running
    val retroArchInfo = remember(recipes, catalogUpdated) { JvpaCatalog.loadRetroArchInfo(context) }
    val localizations = remember(recipes, catalogUpdated) { JvpaCatalog.loadLocalizations(context) }
    val retroArchFullNews = remember(retroArchInfo, selectedLanguage) {
        retroArchInfo.resolveFullNews(selectedLanguage)
    }

    val biosAllPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val msg = JvpaBios.importBiosForAllInstalledGames(context, recipes, uri)
                homeStatusMessage = msg
                VoxDeckSpeechRouter.announce(msg)
            }
        }
    }

    fun triggerUpdateCheck(announceResult: Boolean) {
        if (isCheckingUpdates) return
        scope.launch {
            isCheckingUpdates = true
            try {
                if (JvpaCatalog.refresh(context)) {
                    recipes = JvpaCatalog.load(context)
                    catalogUpdated = true
                }
                val summary = JvpaUpdateManager.checkForUpdates(context, recipes)
                updateSummary = summary
                if (announceResult) {
                    val msg = when {
                        summary.retroArchUpdateCount > 0 && summary.gamesWithAnyUpdateCount > 0 ->
                            "Updates found: RetroArch update for ${summary.retroArchUpdateCount} game(s), " +
                                "${summary.gamesWithAnyUpdateCount} installed game(s) can be updated."
                        summary.retroArchUpdateCount > 0 ->
                            "RetroArch update available for ${summary.retroArchUpdateCount} installed game(s)."
                        summary.gamesWithAnyUpdateCount > 0 ->
                            "Updates available for ${summary.gamesWithAnyUpdateCount} installed JVPA game(s)."
                        summary.byGameId.isEmpty() ->
                            "No JVPA games installed yet. Catalog has ${recipes.size} games."
                        else ->
                            "All installed JVPA games and RetroArch are up to date."
                    }
                    homeStatusMessage = msg
                    VoxDeckSpeechRouter.announce(msg)
                }
            } finally {
                isCheckingUpdates = false
            }
        }
    }

    // Lazy catalog refresh + update check when the JVPA submenu opens.
    LaunchedEffect(Unit) {
        isCheckingUpdates = true
        try {
            if (JvpaCatalog.refresh(context)) {
                recipes = JvpaCatalog.load(context)
                catalogUpdated = true
            }
            updateSummary = JvpaUpdateManager.checkForUpdates(context, recipes)
        } finally {
            isCheckingUpdates = false
        }
    }

    // Consume batch RetroArch / Update All completion right here so it works from both
    // the submenu home and the catalog screen, and re-check update status.
    LaunchedEffect(installState) {
        val current = installState
        if (current.key?.collectionDirName != JvpaInstaller.COLLECTION_DIR_NAME) {
            return@LaunchedEffect
        }
        val isBatch = current.key?.recipeId == JvpaInstaller.RETROARCH_BATCH_ID ||
            current.key?.recipeId == JvpaInstaller.UPDATE_ALL_BATCH_ID
        if (isBatch) {
            when (current) {
                is GameInstallState.Succeeded -> {
                    homeStatusMessage = current.completionMessage
                        ?: "JVPA updates complete."
                    AudiogameInstallController.acknowledgeSuccess(current.key)
                    updateSummary = JvpaUpdateManager.checkForUpdates(context, recipes)
                }
                is GameInstallState.Failed -> {
                    homeStatusMessage = "JVPA update failed: ${current.message}"
                }
                else -> Unit
            }
        }
    }

    BackHandler(enabled = section == "games") { section = "home" }

    when (section) {
        "games" -> Column(modifier = Modifier.fillMaxSize()) {
            OutlinedButton(
                onClick = { section = "home" },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Back to JVPA Menu")
            }
            Spacer(modifier = Modifier.height(8.dp))
            JvpaGamesTab(
                recipes = recipes,
                localizations = localizations,
                catalogUpdated = catalogUpdated,
                selectedLanguage = selectedLanguage,
                onSelectLanguage = ::updateSelectedLanguage,
                updateSummary = updateSummary,
                isCheckingUpdates = isCheckingUpdates,
                retroArchNotes = retroArchInfo.notes,
                retroArchFullNews = retroArchFullNews,
                autoLaunchFolderImport = pendingFolderImport,
                onAutoLaunchFolderImportConsumed = { pendingFolderImport = false },
                onCheckForUpdates = { triggerUpdateCheck(announceResult = true) },
                onRefreshUpdateStatusSilently = { triggerUpdateCheck(announceResult = false) },
                onUpdateAll = {
                    AudiogameInstallController.startJvpaUpdateAll(context, recipes)
                },
                onUpdateAllRetroArch = {
                    AudiogameInstallController.startJvpaRetroArchUpdateAll(context, recipes)
                },
                onOpenSoundSettings = { showSoundSettings = true },
                onOpenWhatsNew = { title, body -> whatsNewTarget = title to body },
                onPlayInstalledGame = onPlayInstalledGame,
                onGameInstalled = onGameInstalled,
                onGameUninstalled = {
                    onGameUninstalled()
                    triggerUpdateCheck(announceResult = false)
                },
                onAddManualFolder = onAddManualFolder,
            )
        }
        else -> {
            val batchRunning = (installState as? GameInstallState.Running)?.takeIf {
                it.key.collectionDirName == JvpaInstaller.COLLECTION_DIR_NAME &&
                    (
                        it.key.recipeId == JvpaInstaller.RETROARCH_BATCH_ID ||
                            it.key.recipeId == JvpaInstaller.UPDATE_ALL_BATCH_ID
                        )
            }
            JvpaSubmenuHome(
                recipes = recipes,
                gameCount = recipes.size,
                selectedLanguage = selectedLanguage,
                onSelectLanguage = ::updateSelectedLanguage,
                updateSummary = updateSummary,
                retroArchNotes = retroArchInfo.notes,
                retroArchFullNews = retroArchFullNews,
                isCheckingUpdates = isCheckingUpdates,
                anyInstallRunning = anyInstallRunning,
                progressStatus = batchRunning?.status,
                statusMessage = homeStatusMessage,
                onBrowseGames = { section = "games" },
                onImportRomFolder = {
                    pendingFolderImport = true
                    section = "games"
                },
                onImportBios = { biosAllPicker.launch(arrayOf("*/*")) },
                onOpenSoundSettings = { showSoundSettings = true },
                onOpenRetroArchWhatsNew = {
                    if (retroArchFullNews.isNotBlank()) {
                        whatsNewTarget = "RetroArch" to retroArchFullNews
                    }
                },
                onUpdateAll = {
                    AudiogameInstallController.startJvpaUpdateAll(context, recipes)
                },
                onUpdateAllRetroArch = {
                    AudiogameInstallController.startJvpaRetroArchUpdateAll(context, recipes)
                },
                onCheckForUpdates = { triggerUpdateCheck(announceResult = true) },
            )
        }
    }

    if (showSoundSettings) {
        JvpaSoundSettingsDialog(
            onDismiss = { showSoundSettings = false },
            onSaved = { msg ->
                showSoundSettings = false
                homeStatusMessage = msg
            },
        )
    }

    whatsNewTarget?.let { (title, body) ->
        JvpaWhatsNewDialog(
            title = title,
            body = body,
            onDismiss = { whatsNewTarget = null },
        )
    }
}

/**
 * The submenu's catalog description. The game count is always the size of
 * the catalog list currently in use — the same list this screen loaded via
 * [JvpaCatalog.load] and swaps in place when the lazy refresh succeeds —
 * never a hardcoded number, because the JVPA catalog changes upstream and a
 * baked-in count would silently go stale. JvpaSubmenuTextTest pins this so
 * the number cannot regress to a literal.
 */
internal fun jvpaSubmenuDescription(gameCount: Int): String =
    "Accessible game packages from JVPA (jeuxvideopouraveugles.fr) that run " +
        "through RetroArch. $gameCount games are in the catalog; the list refreshes " +
        "from JVPA each time you open this page."

@Composable
private fun JvpaSubmenuHome(
    recipes: List<AudiogameRecipe>,
    gameCount: Int,
    selectedLanguage: String,
    onSelectLanguage: (String) -> Unit,
    updateSummary: JvpaUpdateCheckSummary?,
    retroArchNotes: String,
    retroArchFullNews: String,
    isCheckingUpdates: Boolean,
    anyInstallRunning: Boolean,
    progressStatus: String?,
    statusMessage: String,
    onBrowseGames: () -> Unit,
    onImportRomFolder: () -> Unit,
    onImportBios: () -> Unit,
    onOpenSoundSettings: () -> Unit,
    onOpenRetroArchWhatsNew: () -> Unit,
    onUpdateAll: () -> Unit,
    onUpdateAllRetroArch: () -> Unit,
    onCheckForUpdates: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(4.dp),
    ) {
        Text(
            text = "JVPA Games",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = jvpaSubmenuDescription(gameCount),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "JVPA packages do not include game ROMs. After installing a game, give it " +
                "your own ROM: either import it from inside the game's launcher, or use " +
                "Import ROM on the game's card — VoxDeck places the file in the game's rom " +
                "folder, the same place the file would go if you copied it there yourself.",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (updateSummary != null && (updateSummary.retroArchUpdateCount > 0 || updateSummary.gamesWithAnyUpdateCount > 0)) {
            Spacer(modifier = Modifier.height(10.dp))
            val summaryText = buildString {
                if (updateSummary.retroArchUpdateCount > 0) {
                    append(
                        "RetroArch update available for ${updateSummary.retroArchUpdateCount} installed JVPA " +
                            "game${if (updateSummary.retroArchUpdateCount == 1) "" else "s"}. ",
                    )
                }
                if (updateSummary.gamesWithAnyUpdateCount > 0) {
                    append(
                        "${updateSummary.gamesWithAnyUpdateCount} installed " +
                            "game${if (updateSummary.gamesWithAnyUpdateCount == 1) "" else "s"} " +
                            "can be updated while keeping your ROMs, saves, and settings.",
                    )
                }
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (updateSummary.retroArchUpdateCount > 0 && retroArchNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Latest RetroArch changes: $retroArchNotes",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (progressStatus != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = progressStatus,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        } else if (statusMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        val hasAnyUpdates = updateSummary != null &&
            (updateSummary.gamesWithAnyUpdateCount > 0 || updateSummary.retroArchUpdateCount > 0)
        if (hasAnyUpdates) {
            val totalUpdateTargets = maxOf(
                updateSummary!!.gamesWithAnyUpdateCount,
                updateSummary.retroArchUpdateCount,
            )
            Button(
                onClick = onUpdateAll,
                enabled = !anyInstallRunning,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Update All ($totalUpdateTargets " +
                        "game${if (totalUpdateTargets == 1) "" else "s"})",
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (updateSummary.retroArchUpdateCount > 0 &&
                updateSummary.gamesWithAnyUpdateCount > updateSummary.retroArchUpdateCount
            ) {
                OutlinedButton(
                    onClick = onUpdateAllRetroArch,
                    enabled = !anyInstallRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Update RetroArch Only (${updateSummary.retroArchUpdateCount} " +
                            "game${if (updateSummary.retroArchUpdateCount == 1) "" else "s"})",
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        Button(
            onClick = onBrowseGames,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Browse and Install Games")
        }
        Spacer(modifier = Modifier.height(8.dp))
        JvpaLanguageSelectorButton(
            recipes = recipes,
            selectedLanguage = selectedLanguage,
            onSelectLanguage = onSelectLanguage,
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenSoundSettings,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("RetroArch Sound Settings")
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onImportRomFolder,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Import ROMs from a Folder")
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onImportBios,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Import PS1 / PS2 BIOS")
        }
        if (retroArchFullNews.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenRetroArchWhatsNew,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("What's New in RetroArch")
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onCheckForUpdates,
            enabled = !isCheckingUpdates && !anyInstallRunning,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (isCheckingUpdates) "Checking for Updates..." else "Check for Game and RetroArch Updates")
        }
    }
}

package app.gamenative.accessibility.jvpa

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.gamenative.accessibility.agm.AudiogameInstallController
import app.gamenative.accessibility.agm.AudiogameRecipe
import app.gamenative.accessibility.agm.GameInstallState
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter
import kotlinx.coroutines.launch

private enum class JvpaFilter(val label: String) {
    ALL("All Games"),
    INSTALLED("Installed"),
}

/**
 * Screen-reader-first browser and one-tap installer for the JVPA Games
 * catalog (jeuxvideopouraveugles.fr): French accessible game packages built
 * around the RetroArch emulator, each shipping without ROMs.
 *
 * The catalog itself is owned by [JvpaSubmenuScreen]: it loads instantly from
 * the bundled/cached copy and is swapped in place when the background refresh
 * succeeds. Installed games that need a ROM get an Import ROM button, which
 * copies the user's own file into the game's ROM folder — the same place the
 * upstream launcher import (and a manual copy) would put it.
 *
 * Installs are owned by [AudiogameInstallController] (and kept alive by a
 * foreground service), not by this screen: this tab only starts them and
 * observes their state, so leaving the tab — or the app — no longer cancels
 * or hides an install, and a failure stays readable on the game's card.
 */
@Composable
fun JvpaGamesTab(
    recipes: List<AudiogameRecipe>,
    localizations: Map<String, JvpaGameLocalization> = emptyMap(),
    catalogUpdated: Boolean,
    selectedLanguage: String = JvpaLanguage.ALL_LANGUAGES_CODE,
    onSelectLanguage: (String) -> Unit = {},
    updateSummary: JvpaUpdateCheckSummary? = null,
    isCheckingUpdates: Boolean = false,
    retroArchNotes: String = "",
    retroArchFullNews: String = "",
    autoLaunchFolderImport: Boolean,
    onAutoLaunchFolderImportConsumed: () -> Unit,
    onCheckForUpdates: () -> Unit = {},
    onRefreshUpdateStatusSilently: () -> Unit = {},
    onUpdateAll: () -> Unit = {},
    onUpdateAllRetroArch: () -> Unit = {},
    onOpenSoundSettings: () -> Unit = {},
    onOpenWhatsNew: (title: String, body: String) -> Unit = { _, _ -> },
    onPlayInstalledGame: (installedPath: String) -> Unit = {},
    onGameInstalled: (installedPath: String) -> Unit,
    onGameUninstalled: () -> Unit = {},
    onAddManualFolder: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val catalog = recipes
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(JvpaFilter.ALL) }
    var uninstallingRecipeId by remember { mutableStateOf<String?>(null) }
    var pendingUninstall by remember { mutableStateOf<AudiogameRecipe?>(null) }
    var helpRecipe by remember { mutableStateOf<AudiogameRecipe?>(null) }
    var statusMessage by remember { mutableStateOf("") }
    var installCounter by remember { mutableIntStateOf(0) }
    var romCounter by remember { mutableIntStateOf(0) }
    var pendingRomRecipe by remember { mutableStateOf<AudiogameRecipe?>(null) }
    var pendingBiosRecipe by remember { mutableStateOf<AudiogameRecipe?>(null) }

    val installState by AudiogameInstallController.state.collectAsState()
    val anyInstallRunning = installState is GameInstallState.Running

    // Consume a finished JVPA install once: refresh the list, fire the
    // library callback, and clear the success so it is not re-consumed on
    // the next composition. A failure is only mirrored into the status
    // line — the controller keeps it on the game's card until a retry.
    // (Speech announcements for installs are the controller's job now.)
    LaunchedEffect(installState) {
        val current = installState
        if (current.key?.collectionDirName != JvpaInstaller.COLLECTION_DIR_NAME) {
            return@LaunchedEffect
        }
        val isBatch = current.key?.recipeId == JvpaInstaller.RETROARCH_BATCH_ID ||
            current.key?.recipeId == JvpaInstaller.UPDATE_ALL_BATCH_ID
        if (isBatch) {
            when (current) {
                is GameInstallState.Running -> statusMessage = current.status
                is GameInstallState.Succeeded -> {
                    installCounter++
                    statusMessage = current.completionMessage
                        ?: "JVPA updates complete."
                }
                is GameInstallState.Failed -> {
                    statusMessage = "JVPA update failed: ${current.message}"
                }
                else -> Unit
            }
            return@LaunchedEffect
        }
        when (current) {
            is GameInstallState.Succeeded -> {
                installCounter++
                statusMessage = current.completionMessage
                    ?: "${current.gameName} installed and added to My Library."
                if (current.installedPath.isNotBlank()) {
                    onGameInstalled(current.installedPath)
                }
                AudiogameInstallController.acknowledgeSuccess(current.key)
                onRefreshUpdateStatusSilently()
            }
            is GameInstallState.Failed -> {
                statusMessage = "Failed to install ${current.gameName}: ${current.message}"
            }
            else -> Unit
        }
    }

    val romPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val recipe = pendingRomRecipe
        pendingRomRecipe = null
        if (uri != null && recipe != null) {
            scope.launch {
                val message = JvpaRomImporter.importRom(context, recipe, uri)
                statusMessage = message
                VoxDeckSpeechRouter.announce(message)
                romCounter++
            }
        }
    }

    val biosPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val recipe = pendingBiosRecipe
        pendingBiosRecipe = null
        if (uri != null && recipe != null) {
            scope.launch {
                val message = JvpaBios.importBiosForGame(context, recipe, uri)
                statusMessage = message
                VoxDeckSpeechRouter.announce(message)
                romCounter++
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val message = JvpaRomImporter.importRomsFromFolder(context, catalog, uri)
                statusMessage = message
                VoxDeckSpeechRouter.announce(message)
                romCounter++
            }
        }
    }

    LaunchedEffect(autoLaunchFolderImport) {
        if (autoLaunchFolderImport) {
            onAutoLaunchFolderImportConsumed()
            folderPicker.launch(null)
        }
    }

    val filtered = remember(catalog, localizations, selectedLanguage, search, filter, installCounter) {
        JvpaLanguage.filterRecipes(catalog, selectedLanguage).filter { game ->
            val matchesFilter = when (filter) {
                JvpaFilter.ALL -> true
                JvpaFilter.INSTALLED -> JvpaInstaller.isInstalled(context, game)
            }
            val loc = localizations[game.id]
            val localizedName = loc?.resolveName(selectedLanguage, game.name) ?: game.name
            val localizedDesc = loc?.resolveDescription(selectedLanguage, game.notes) ?: game.notes
            val matchesSearch = search.isBlank() ||
                game.name.contains(search, ignoreCase = true) ||
                localizedName.contains(search, ignoreCase = true) ||
                game.notes.contains(search, ignoreCase = true) ||
                localizedDesc.contains(search, ignoreCase = true)
            matchesFilter && matchesSearch
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            label = { Text("Search JVPA Games (${catalog.size} games)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(JvpaFilter.entries) { f ->
                FilterChip(
                    selected = f == filter,
                    onClick = { filter = f },
                    label = { Text(f.label) },
                )
            }
        }

        if (catalogUpdated) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Game list updated from JVPA.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (statusMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "${filtered.size} JVPA game(s)",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            OutlinedButton(onClick = onAddManualFolder) {
                Text("Add Local Folder")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        val hasAnyUpdates = updateSummary != null &&
            (updateSummary.gamesWithAnyUpdateCount > 0 || updateSummary.retroArchUpdateCount > 0)
        if (hasAnyUpdates) {
            val totalUpdateTargets = maxOf(
                updateSummary!!.gamesWithAnyUpdateCount,
                updateSummary.retroArchUpdateCount,
            )
            Button(
                onClick = onUpdateAll,
                enabled = !anyInstallRunning && uninstallingRecipeId == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Update All ($totalUpdateTargets " +
                        "game${if (totalUpdateTargets == 1) "" else "s"})",
                )
            }
            if (updateSummary.retroArchUpdateCount > 0 && retroArchNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Latest RetroArch changes: $retroArchNotes",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { folderPicker.launch(null) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Import ROMs")
            }
            OutlinedButton(
                onClick = onOpenSoundSettings,
                modifier = Modifier.weight(1f),
            ) {
                Text("Sound Settings")
            }
            OutlinedButton(
                onClick = onCheckForUpdates,
                enabled = !isCheckingUpdates && !anyInstallRunning,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (isCheckingUpdates) "Checking..." else "Updates")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        JvpaLanguageSelectorButton(
            recipes = catalog,
            selectedLanguage = selectedLanguage,
            onSelectLanguage = onSelectLanguage,
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (filtered.isEmpty()) {
                item(key = "_empty") {
                    val emptyMessage = if (selectedLanguage.isNotBlank()) {
                        "No JVPA games match ${JvpaLanguage.displayName(selectedLanguage)} with the current filter."
                    } else {
                        "No JVPA games match the current filter."
                    }
                    Text(
                        text = emptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(filtered, key = { it.id }) { recipe ->
                val installed = remember(recipe.id, installCounter) {
                    JvpaInstaller.isInstalled(context, recipe)
                }
                val installDir = remember(recipe.id) {
                    JvpaInstaller.gameInstallDir(context, recipe)
                }
                val gameFolder = remember(recipe.id, recipe.launcherExe) {
                    JvpaRom.gameFolder(installDir, recipe)
                }
                val updateStatus = if (installed) updateSummary?.byGameId?.get(recipe.id) else null
                val romSpec = if (installed) JvpaRomSpecs.forGame(recipe.id) else null
                val romFileNames = if (romSpec != null) {
                    remember(recipe.id, installCounter, romCounter) {
                        JvpaRom.presentRoms(gameFolder, romSpec).map { it.name }
                    }
                } else {
                    emptyList()
                }
                val biosSpec = if (installed) JvpaBiosSpecs.forGame(recipe.id) else null
                val biosStatus = if (biosSpec != null) {
                    remember(recipe.id, installCounter, romCounter) {
                        JvpaBios.statusSummary(gameFolder, biosSpec)
                    }
                } else {
                    null
                }
                val loc = localizations[recipe.id]
                val displayName = remember(loc, selectedLanguage, recipe.name) {
                    loc?.resolveName(selectedLanguage, recipe.name) ?: recipe.name
                }
                val displayDescription = remember(loc, selectedLanguage, recipe.notes) {
                    loc?.resolveDescription(selectedLanguage, recipe.notes) ?: recipe.notes
                }
                val fullNews = remember(loc, selectedLanguage) {
                    loc?.resolveFullNews(selectedLanguage).orEmpty()
                }
                val cardState = installState.takeIf {
                    it.key?.collectionDirName == JvpaInstaller.COLLECTION_DIR_NAME &&
                        it.key?.recipeId == recipe.id
                }
                JvpaGameCard(
                    recipe = recipe,
                    displayName = displayName,
                    displayDescription = displayDescription,
                    installed = installed,
                    updateStatus = updateStatus,
                    isBusy = cardState is GameInstallState.Running,
                    anyBusy = anyInstallRunning || uninstallingRecipeId != null,
                    progressStatus = (cardState as? GameInstallState.Running)?.status,
                    failureMessage = (cardState as? GameInstallState.Failed)?.message,
                    romFileNames = romFileNames,
                    biosStatus = biosStatus,
                    hasWhatsNew = fullNews.isNotBlank(),
                    onPlay = if (installed) {
                        { onPlayInstalledGame(installDir.absolutePath) }
                    } else {
                        null
                    },
                    onImportRom = if (romSpec != null) {
                        {
                            pendingRomRecipe = recipe
                            romPicker.launch(arrayOf("*/*"))
                        }
                    } else {
                        null
                    },
                    onImportBios = if (biosSpec != null) {
                        {
                            pendingBiosRecipe = recipe
                            biosPicker.launch(arrayOf("*/*"))
                        }
                    } else {
                        null
                    },
                    onWhatsNew = if (fullNews.isNotBlank()) {
                        { onOpenWhatsNew(displayName, fullNews) }
                    } else {
                        null
                    },
                    onInstall = {
                        val isUpdate = installed && updateStatus?.hasAnyUpdate == true
                        AudiogameInstallController.startInstall(
                            context = context,
                            recipe = recipe,
                            collectionDirName = JvpaInstaller.COLLECTION_DIR_NAME,
                            cacheDirName = JvpaInstaller.CACHE_DIR_NAME,
                            forceReinstall = installed && !isUpdate,
                        )
                    },
                    onOpenHelp = { helpRecipe = recipe },
                    onRequestUninstall = { pendingUninstall = recipe },
                )
            }
        }
    }

    pendingUninstall?.let { recipe ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text("Uninstall ${recipe.name}?") },
            text = {
                Text("This will delete ${recipe.name}, its downloaded files, and its Wine container from VoxDeck.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingUninstall = null
                        uninstallingRecipeId = recipe.id
                        statusMessage = "Uninstalling ${recipe.name}"
                        VoxDeckSpeechRouter.announce(statusMessage)
                        scope.launch {
                            val result = JvpaInstaller.uninstall(context, recipe)
                            uninstallingRecipeId = null
                            result.onSuccess { msg ->
                                installCounter++
                                onGameUninstalled()
                                statusMessage = msg
                                VoxDeckSpeechRouter.announce(msg)
                            }.onFailure { err ->
                                statusMessage = "Failed to uninstall ${recipe.name}: ${err.message}"
                                VoxDeckSpeechRouter.announce(statusMessage)
                            }
                        }
                    },
                ) {
                    Text("Uninstall", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    helpRecipe?.let { recipe ->
        app.gamenative.accessibility.ui.VoxDeckHelpDialog(
            onDismiss = { helpRecipe = null },
            gameName = recipe.name,
            gameId = recipe.id,
            gameSourceLabel = "JVPA Games",
        )
    }
}

@Composable
private fun JvpaGameCard(
    recipe: AudiogameRecipe,
    displayName: String,
    displayDescription: String,
    installed: Boolean,
    updateStatus: JvpaGameUpdateStatus?,
    isBusy: Boolean,
    anyBusy: Boolean,
    progressStatus: String?,
    failureMessage: String?,
    romFileNames: List<String>,
    biosStatus: String?,
    hasWhatsNew: Boolean,
    onPlay: (() -> Unit)?,
    onImportRom: (() -> Unit)?,
    onImportBios: (() -> Unit)?,
    onWhatsNew: (() -> Unit)?,
    onInstall: () -> Unit,
    onOpenHelp: () -> Unit,
    onRequestUninstall: () -> Unit,
) {
    val typeLabel = when {
        !recipe.hasDownload -> "Manual files required"
        else -> "Direct archive"
    }
    val speechHint = buildString {
        if (recipe.usesTolkOrNvda) append("NVDA/Tolk")
        if (recipe.usesSapi) {
            if (isNotEmpty()) append(" + ")
            append("SAPI 5")
        }
        if (isEmpty()) append("Windows audio game")
    }
    val hasUpdate = installed && updateStatus?.hasAnyUpdate == true

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = buildString {
                    append("$typeLabel, $speechHint")
                    if (installed) {
                        append(", Installed")
                        if (updateStatus != null) {
                            append(", ${updateStatus.summaryLabel()}")
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            val languagesSummary = remember(recipe.languages) {
                JvpaLanguage.formatGameLanguages(recipe.languages)
            }
            if (languagesSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Languages: $languagesSummary",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (displayDescription.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = displayDescription,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (progressStatus != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = progressStatus,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (failureMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Install failed: $failureMessage",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (onPlay != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onPlay,
                    enabled = !anyBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Play $displayName"
                        },
                ) {
                    Text(
                        text = "Play",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = onInstall,
                    enabled = recipe.hasDownload && !anyBusy,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            contentDescription = when {
                                isBusy -> "Working on $displayName"
                                hasUpdate -> "Update $displayName"
                                installed -> "Reinstall $displayName"
                                recipe.hasDownload -> "Install $displayName"
                                else -> "$displayName, manual setup required"
                            }
                        },
                ) {
                    Text(
                        text = when {
                            isBusy -> "Working..."
                            hasUpdate -> "Update"
                            installed -> "Reinstall"
                            recipe.hasDownload -> "Install"
                            else -> "Manual Setup Required"
                        },
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                if (installed) {
                    OutlinedButton(
                        onClick = onRequestUninstall,
                        enabled = !anyBusy,
                        modifier = Modifier
                            .weight(1f)
                            .semantics {
                                contentDescription = "Uninstall $displayName"
                            },
                    ) {
                        Text(
                            text = "Uninstall",
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
            }
            if (onImportRom != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (romFileNames.isEmpty()) {
                        "No ROM imported yet. This game needs a ROM file to play."
                    } else {
                        "ROM ready: ${romFileNames.joinToString(", ")}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onImportRom,
                    enabled = !anyBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Import ROM for $displayName"
                        },
                ) {
                    Text(
                        text = if (romFileNames.isEmpty()) "Import ROM" else "Import Another ROM",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
            if (onImportBios != null && biosStatus != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = biosStatus,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onImportBios,
                    enabled = !anyBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Import BIOS for $displayName"
                        },
                ) {
                    Text(
                        text = "Import BIOS",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (hasWhatsNew && onWhatsNew != null) {
                    OutlinedButton(
                        onClick = onWhatsNew,
                        modifier = Modifier
                            .weight(1f)
                            .semantics {
                                contentDescription = "What's new for $displayName"
                            },
                    ) {
                        Text(
                            text = "What's New",
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenHelp,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            contentDescription = "Controls and gestures help for $displayName"
                        },
                ) {
                    Text(
                        text = "Controls & Help",
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

package app.gamenative.accessibility.jvpa

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.gamenative.accessibility.agm.AudiogameRecipe
import app.gamenative.accessibility.speech.VoxDeckSpeechRouter

/**
 * Screen-reader-first "Game language" selector matching upstream JVPAGames:
 * a single button showing the current choice that opens a scrollable radio list
 * of "All languages" plus every language offered by the catalog.
 */
@Composable
internal fun JvpaLanguageSelectorButton(
    recipes: List<AudiogameRecipe>,
    selectedLanguage: String,
    onSelectLanguage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDialog by remember { mutableStateOf(false) }
    val options = remember(recipes) { JvpaLanguage.availableOptions(recipes) }
    val currentLabel = remember(selectedLanguage) { JvpaLanguage.displayName(selectedLanguage) }

    OutlinedButton(
        onClick = { showDialog = true },
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription =
                    "Game language: $currentLabel. Tap to filter JVPA games by language and set the language JVPA games launch in."
            },
    ) {
        Text(
            text = "Game language: $currentLabel",
            modifier = Modifier.clearAndSetSemantics {},
        )
    }

    if (showDialog) {
        JvpaLanguagePickerDialog(
            options = options,
            selectedLanguage = selectedLanguage,
            onDismiss = { showDialog = false },
            onSelect = { option ->
                showDialog = false
                onSelectLanguage(option.code)
                val msg = if (option.isAll) {
                    "Game language set to All languages. ${option.gameCount} games shown; games follow your device language."
                } else {
                    "Game language set to ${option.displayName}. ${option.gameCount} " +
                        "game${if (option.gameCount == 1) "" else "s"} available. " +
                        "JVPA games will launch in ${option.displayName}."
                }
                VoxDeckSpeechRouter.announce(msg)
            },
        )
    }
}

@Composable
private fun JvpaLanguagePickerDialog(
    options: List<JvpaLanguageOption>,
    selectedLanguage: String,
    onDismiss: () -> Unit,
    onSelect: (JvpaLanguageOption) -> Unit,
) {
    val normSelected = JvpaLanguage.normalizeCode(selectedLanguage)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Game language") },
        text = {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
            ) {
                items(options, key = { it.code.ifEmpty { "_all" } }) { option ->
                    val isSelected = option.code == normSelected
                    val countLabel = "${option.gameCount} game${if (option.gameCount == 1) "" else "s"}"
                    val buttonText = if (isSelected) {
                        "${option.displayName} ($countLabel) — Selected"
                    } else {
                        "${option.displayName} ($countLabel)"
                    }
                    val itemModifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            role = Role.RadioButton
                            selected = isSelected
                            contentDescription = "${option.displayName}, $countLabel"
                        }
                    if (isSelected) {
                        Button(
                            onClick = { onSelect(option) },
                            modifier = itemModifier,
                        ) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = buttonText,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSelect(option) },
                            modifier = itemModifier,
                        ) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = buttonText,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

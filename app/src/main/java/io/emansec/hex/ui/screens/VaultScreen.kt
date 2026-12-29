package io.emansec.hex.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.emansec.hex.data.DeliveryMode
import io.emansec.hex.data.PersonalLexiconLogic
import io.emansec.hex.data.VaultEntry
import io.emansec.hex.ui.bubble.HexRuneMark
import io.emansec.hex.ui.bubble.HexRuneVisualMode
import io.emansec.hex.ui.components.ObsidianCard
import io.emansec.hex.ui.components.TactileActionButton
import io.emansec.hex.ui.theme.HexPalette
import io.emansec.hex.ui.theme.HexType
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val VAULT_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm · dd/MM", Locale.getDefault())

private enum class VaultFilter(val label: String) {
    ALL("Todos"),
    INJECTED("Colados"),
    CLIPBOARD("Copiados"),
    PT("PT"),
    EN("EN")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VaultScreen(
    entries: List<VaultEntry>,
    savedTerms: Set<String>,
    onCopyEntry: (VaultEntry) -> Unit,
    onDeleteEntry: (VaultEntry) -> Unit,
    onSaveVocabInput: (String) -> Boolean
) {
    var query by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(VaultFilter.ALL) }
    var copiedId by remember { mutableStateOf<String?>(null) }
    var vocabPickerEntry by remember { mutableStateOf<VaultEntry?>(null) }
    var vocabManualInput by remember { mutableStateOf("") }

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1100L)
            copiedId = null
        }
    }

    val filtered = remember(entries, query, activeFilter) {
        entries.filter { item ->
            val matchesFilter = when (activeFilter) {
                VaultFilter.ALL -> true
                VaultFilter.INJECTED -> item.deliveryMode == DeliveryMode.INJECTED_TO_CHAT
                VaultFilter.CLIPBOARD -> item.deliveryMode == DeliveryMode.SAVED_TO_CLIPBOARD
                VaultFilter.PT -> item.language.startsWith("PT", ignoreCase = true)
                VaultFilter.EN -> item.language.startsWith("EN", ignoreCase = true)
            }
            val matchesQuery = query.isBlank() ||
                item.text.contains(query, ignoreCase = true) ||
                item.targetAppLabel.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp + navBottomPad),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "vault_header", contentType = "search") {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Buscar",
                            tint = HexPalette.InkSubtle,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    placeholder = {
                        Text(
                            "Buscar transcrições...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = HexPalette.InkSubtle
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = HexPalette.InkPrimary),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HexPalette.AccentPrimary.copy(alpha = 0.6f),
                        unfocusedBorderColor = HexPalette.Hairline,
                        focusedContainerColor = HexPalette.Surface1,
                        unfocusedContainerColor = HexPalette.Surface1,
                        focusedTextColor = HexPalette.InkPrimary,
                        unfocusedTextColor = HexPalette.InkPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    for (i in VaultFilter.entries.indices) {
                        val filter = VaultFilter.entries[i]
                        val selected = filter == activeFilter
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) HexPalette.Surface3 else HexPalette.Surface1)
                                .clickable { activeFilter = filter }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = filter.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) HexPalette.InkPrimary else HexPalette.InkSubtle,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "vault_empty", contentType = "empty") {
                ObsidianCard {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp, horizontal = 8.dp)
                    ) {
                        HexRuneMark(mode = HexRuneVisualMode.IDLE, size = 32.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (entries.isEmpty()) "Sem transcrições ainda" else "Nenhum resultado",
                            style = MaterialTheme.typography.titleMedium,
                            color = HexPalette.InkPrimary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (entries.isEmpty()) {
                                "Segure a bolha em qualquer app. Seus ditados ficam salvos localmente por 7 dias."
                            } else {
                                "Tente outro termo ou limpe os filtros."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkSubtle
                        )
                        if (entries.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            TactileActionButton(
                                label = "Limpar filtros",
                                primary = false,
                                onClick = {
                                    query = ""
                                    activeFilter = VaultFilter.ALL
                                }
                            )
                        }
                    }
                }
            }
        } else {
            items(
                items = filtered,
                key = { it.id },
                contentType = { "entry" }
            ) { item ->
                VaultEntryCard(
                    entry = item,
                    isJustCopiedProvider = { copiedId == item.id },
                    onCopy = {
                        copiedId = item.id
                        onCopyEntry(item)
                    },
                    onTeachWord = {
                        vocabManualInput = ""
                        vocabPickerEntry = item
                    },
                    onDelete = { onDeleteEntry(item) }
                )
            }
        }
    }

    val pickedEntry = vocabPickerEntry
    if (pickedEntry != null) {
        val candidates = remember(pickedEntry.id, savedTerms) {
            PersonalLexiconLogic.extractCandidateWords(pickedEntry.text, savedTerms)
        }
        val submitManual = {
            if (onSaveVocabInput(vocabManualInput)) {
                vocabManualInput = ""
                vocabPickerEntry = null
            }
        }

        AlertDialog(
            onDismissRequest = { vocabPickerEntry = null },
            containerColor = HexPalette.Surface1,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = "Salvar no vocabulário",
                    style = MaterialTheme.typography.titleMedium,
                    color = HexPalette.InkPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (candidates.isNotEmpty()) {
                        Text(
                            text = "Toque em uma palavra para fixar:",
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkSubtle
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (i in candidates.indices) {
                                val word = candidates[i]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 32.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HexPalette.Surface2)
                                        .clickable {
                                            onSaveVocabInput(word)
                                            vocabPickerEntry = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = HexPalette.AccentBright,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = word,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = HexPalette.InkPrimary
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = vocabManualInput,
                        onValueChange = { vocabManualInput = it },
                        placeholder = {
                            Text(
                                text = "Corrigir (ex: errado = Certo)",
                                style = MaterialTheme.typography.bodySmall,
                                color = HexPalette.InkSubtle
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = HexPalette.InkPrimary),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitManual() }),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HexPalette.AccentPrimary.copy(alpha = 0.6f),
                            unfocusedBorderColor = HexPalette.Hairline,
                            focusedContainerColor = HexPalette.CanvasVoid,
                            unfocusedContainerColor = HexPalette.CanvasVoid,
                            focusedTextColor = HexPalette.InkPrimary,
                            unfocusedTextColor = HexPalette.InkPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TactileActionButton(
                    label = "Salvar",
                    primary = true,
                    enabled = vocabManualInput.trim().length >= 2,
                    onClick = { submitManual() }
                )
            },
            dismissButton = {
                TextButton(onClick = { vocabPickerEntry = null }) {
                    Text(
                        text = "Fechar",
                        style = MaterialTheme.typography.labelLarge,
                        color = HexPalette.InkMuted
                    )
                }
            }
        )
    }
}

@Composable
private fun VaultEntryCard(
    entry: VaultEntry,
    isJustCopiedProvider: () -> Boolean,
    onCopy: () -> Unit,
    onTeachWord: () -> Unit,
    onDelete: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val isJustCopied = isJustCopiedProvider()
    val isInjected = entry.deliveryMode == DeliveryMode.INJECTED_TO_CHAT
    val timeLabel = remember(entry.timestampMs) {
        VAULT_TIME_FORMATTER.format(
            Instant.ofEpochMilli(entry.timestampMs).atZone(ZoneId.systemDefault())
        )
    }

    ObsidianCard(
        modifier = Modifier
            .clickable { expanded = !expanded }
            .animateContentSize(
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (isInjected) entry.targetAppLabel else "Copiado",
                style = MaterialTheme.typography.labelMedium,
                color = if (isInjected) HexPalette.EmeraldInjected else HexPalette.InkMuted
            )
            Text(
                text = "${entry.language} · ${String.format(Locale.US, "%.1fs", entry.durationSec)} · $timeLabel",
                style = HexType.TabularNumeric,
                color = HexPalette.InkSubtle
            )
        }

        Spacer(Modifier.height(8.dp))

        Text(
            text = entry.text,
            style = MaterialTheme.typography.bodyLarge,
            color = HexPalette.InkPrimary,
            maxLines = if (expanded) 40 else 4,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HexPalette.Surface2)
                        .clickable(onClick = onDelete)
                        .padding(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remover ditado",
                        tint = HexPalette.InkSubtle,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HexPalette.Surface2)
                        .clickable(onClick = onTeachWord)
                        .padding(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkAdd,
                        contentDescription = "Salvar palavra no vocabulário",
                        tint = HexPalette.InkMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isJustCopied) HexPalette.EmeraldWash else HexPalette.Surface2)
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = if (isJustCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (isJustCopied) HexPalette.EmeraldInjected else HexPalette.InkPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (isJustCopied) "Copiado" else "Copiar",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isJustCopied) HexPalette.EmeraldInjected else HexPalette.InkPrimary
                )
            }
        }
    }
}

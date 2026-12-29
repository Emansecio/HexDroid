package io.emansec.hex.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.emansec.hex.asr.AsrModelPack
import io.emansec.hex.asr.ModelEngineState
import io.emansec.hex.data.HexSettings
import io.emansec.hex.data.LexiconSnapshot
import io.emansec.hex.data.PersonalLexiconLogic
import io.emansec.hex.ui.components.ObsidianCard
import io.emansec.hex.ui.components.QuietStatusBadge
import io.emansec.hex.ui.components.TactileActionButton
import io.emansec.hex.ui.theme.HexPalette
import io.emansec.hex.ui.theme.HexType

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EnginesScreen(
    catalog: List<AsrModelPack>,
    installedPackIds: Set<String>,
    activePackId: String,
    engineState: ModelEngineState,
    downloadingPackId: String?,
    downloadProgress: Float,
    settings: HexSettings,
    lexicon: LexiconSnapshot,
    onSelectPack: (AsrModelPack) -> Unit,
    onToggleLivePreview: (Boolean) -> Unit,
    onToggleFillerCleanup: (Boolean) -> Unit,
    onToggleAutoLearn: (Boolean) -> Unit,
    onAddVocabInput: (String) -> Boolean,
    onRemoveSavedVocab: (String) -> Unit,
    onPromoteLearnedWord: (String) -> Unit,
    onDismissLearnedWord: (String) -> Unit,
    onPromoteAutoCorrection: (String) -> Unit,
    onDismissAutoCorrection: (String) -> Unit
) {
    val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var vocabDraft by remember { mutableStateOf("") }
    val learnedActive = remember(lexicon.learned) {
        lexicon.learned
            .filter { it.count >= PersonalLexiconLogic.AUTO_LEARN_MIN_COUNT }
            .take(18)
    }

    val submitVocab = {
        if (onAddVocabInput(vocabDraft)) {
            vocabDraft = ""
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp + navBottomPad)
    ) {
        Text(
            text = "Vocabulário pessoal",
            style = HexType.SectionTitle,
            color = HexPalette.InkMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        ObsidianCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Palavras e correções",
                    style = MaterialTheme.typography.titleMedium,
                    color = HexPalette.InkPrimary
                )
                val summary = buildString {
                    append("${lexicon.saved.size} salvas")
                    if (lexicon.autoCorrections.isNotEmpty()) {
                        append(" · ${lexicon.autoCorrections.size} correções")
                    }
                    if (learnedActive.isNotEmpty()) {
                        append(" · ${learnedActive.size} aprendidas")
                    }
                }
                Text(
                    text = summary,
                    style = HexType.TabularNumeric,
                    color = HexPalette.InkSubtle
                )
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = "Reforça nomes, marcas e termos no motor offline. Use \"errado = Certo\" para corrigir pronúncias.",
                style = MaterialTheme.typography.bodySmall,
                color = HexPalette.InkSubtle
            )

            Spacer(Modifier.height(12.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = vocabDraft,
                    onValueChange = { vocabDraft = it },
                    placeholder = {
                        Text(
                            text = "Ex: Supabase ou clode = Claude",
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkSubtle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = HexPalette.InkPrimary),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitVocab() }),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HexPalette.AccentPrimary.copy(alpha = 0.6f),
                        unfocusedBorderColor = HexPalette.Hairline,
                        focusedContainerColor = HexPalette.CanvasVoid,
                        unfocusedContainerColor = HexPalette.CanvasVoid,
                        focusedTextColor = HexPalette.InkPrimary,
                        unfocusedTextColor = HexPalette.InkPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )

                TactileActionButton(
                    label = "Salvar",
                    primary = true,
                    enabled = vocabDraft.trim().length >= 2,
                    onClick = { submitVocab() },
                    modifier = Modifier.height(54.dp)
                )
            }

            if (lexicon.saved.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    for (i in lexicon.saved.indices) {
                        val item = lexicon.saved[i]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HexPalette.Surface2)
                                .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
                        ) {
                            Text(
                                text = if (item.alias != null) "${item.alias} → ${item.term}" else item.term,
                                style = MaterialTheme.typography.labelMedium,
                                color = HexPalette.InkPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onRemoveSavedVocab(item.id) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remover ${item.term}",
                                    tint = HexPalette.InkSubtle,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            EngineToggleRow(
                title = "Aprender erros e palavras no automático",
                subtitle = "Usa o texto do campo como contexto, memoriza correções feitas por você e reforça termos frequentes.",
                checked = settings.autoLearnVocabulary,
                onCheckedChange = onToggleAutoLearn
            )

            if (settings.autoLearnVocabulary && lexicon.autoCorrections.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Correções aprendidas (toque para fixar)",
                    style = MaterialTheme.typography.labelMedium,
                    color = HexPalette.InkSubtle
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val visibleFixes = lexicon.autoCorrections.take(12)
                    for (i in visibleFixes.indices) {
                        val fix = visibleFixes[i]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HexPalette.CanvasVoid)
                                .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onPromoteAutoCorrection(fix.id) }
                                    .padding(horizontal = 2.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Fixar ${fix.rightPhrase}",
                                    tint = HexPalette.EmeraldInjected,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "${fix.wrongPhrase} → ${fix.rightPhrase}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = HexPalette.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onDismissAutoCorrection(fix.id) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Ignorar correção ${fix.wrongPhrase}",
                                    tint = HexPalette.InkDisabled,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (settings.autoLearnVocabulary && learnedActive.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Aprendidas pelo uso (toque para fixar)",
                    style = MaterialTheme.typography.labelMedium,
                    color = HexPalette.InkSubtle
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    for (i in learnedActive.indices) {
                        val stat = learnedActive[i]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HexPalette.CanvasVoid)
                                .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onPromoteLearnedWord(stat.normalizedKey) }
                                    .padding(horizontal = 2.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Fixar ${stat.displayForm}",
                                    tint = HexPalette.AccentBright,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stat.displayForm,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = HexPalette.InkMuted,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "${stat.count}×",
                                    style = HexType.TabularNumeric,
                                    color = HexPalette.InkSubtle
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onDismissLearnedWord(stat.normalizedKey) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Ignorar ${stat.displayForm}",
                                    tint = HexPalette.InkDisabled,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "Transcrição",
            style = HexType.SectionTitle,
            color = HexPalette.InkMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        ObsidianCard {
            EngineToggleRow(
                title = "Digitar ao vivo enquanto fala",
                subtitle = "Escreve em tempo real no campo aberto enquanto você segura a bolha e refina ao soltar.",
                checked = settings.liveStreamingPreview,
                onCheckedChange = onToggleLivePreview
            )
            Spacer(Modifier.height(14.dp))
            EngineToggleRow(
                title = "Limpar hesitações",
                subtitle = "Remove pausas faladas como \"hum\" e \"ahn\".",
                checked = settings.fillerCleanup,
                onCheckedChange = onToggleFillerCleanup
            )
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = "Pacotes offline",
            style = HexType.SectionTitle,
            color = HexPalette.InkMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        for (i in catalog.indices) {
            val pack = catalog[i]
            val isSelected = pack.id == activePackId
            val isInstalled = pack.id in installedPackIds
            val isDownloadingThis = downloadingPackId == pack.id
            val isReadySelected = isSelected && (
                engineState is ModelEngineState.Ready || engineState is ModelEngineState.Standby
            )

            ObsidianCard(
                elevated = isSelected,
                accentBorder = if (isSelected) HexPalette.AccentPrimary else null
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = pack.languagesLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = HexPalette.InkPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${pack.sizeMbLabel} · ${if (pack.bundledInApk) "Integrado offline" else "Download sob demanda"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkMuted
                        )
                    }

                    if (isReadySelected) {
                        QuietStatusBadge(
                            label = "Ativo",
                            tint = HexPalette.EmeraldInjected,
                            background = HexPalette.EmeraldWash,
                            showDot = true
                        )
                    }
                }

                if (isDownloadingThis) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { downloadProgress },
                        color = HexPalette.AccentBright,
                        trackColor = HexPalette.Surface3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                } else if (!isSelected) {
                    Spacer(Modifier.height(12.dp))
                    TactileActionButton(
                        label = if (isInstalled) "Ativar pacote" else "Baixar (${pack.sizeMbLabel})",
                        primary = !isInstalled,
                        onClick = { onSelectPack(pack) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun EngineToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = HexPalette.InkPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = HexPalette.InkSubtle
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = HexPalette.InkPrimary,
                checkedTrackColor = HexPalette.AccentPrimary,
                uncheckedThumbColor = HexPalette.InkSubtle,
                uncheckedTrackColor = HexPalette.Surface3,
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

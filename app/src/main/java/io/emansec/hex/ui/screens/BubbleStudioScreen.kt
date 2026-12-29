package io.emansec.hex.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.DeliveryMode
import io.emansec.hex.data.HapticStrength
import io.emansec.hex.data.HexSettings
import io.emansec.hex.service.BubbleState
import io.emansec.hex.ui.bubble.HexMorphingPillSurface
import io.emansec.hex.ui.components.ObsidianCard
import io.emansec.hex.ui.components.SegmentedChoiceRow
import io.emansec.hex.ui.components.TactileActionButton
import io.emansec.hex.ui.theme.HexPalette
import io.emansec.hex.ui.theme.HexType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlin.math.sin

@Composable
fun BubbleStudioScreen(
    settings: HexSettings,
    feedback: HexFeedbackEngine,
    onUpdateSettings: ((HexSettings) -> HexSettings) -> Unit
) {
    var previewKey by remember { mutableStateOf("PTT") }
    val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp + navBottomPad)
    ) {
        // Isolated Choreography Preview (animated waveform never recomposes the settings below)
        ChoreographyStageCard(
            previewKey = previewKey,
            bubbleSizeDp = settings.bubbleSizeDp,
            liveStreamingPreview = settings.liveStreamingPreview,
            dockedRight = settings.dockedRight,
            onSelectPreview = { previewKey = it }
        )

        // Size & Auto-dim
        ObsidianCard {
            Text(
                text = "Tamanho e repouso",
                style = HexType.SectionTitle,
                color = HexPalette.InkMuted
            )
            Spacer(Modifier.height(10.dp))
            SegmentedChoiceRow(
                options = listOf(
                    "42" to "P · 42dp",
                    "48" to "M · 48dp",
                    "56" to "G · 56dp"
                ),
                selectedKey = settings.bubbleSizeDp.toString(),
                onSelect = { chosen ->
                    val dp = chosen.toIntOrNull() ?: 48
                    onUpdateSettings { it.copy(bubbleSizeDp = dp) }
                }
            )

            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Esmaecer após inatividade",
                    style = MaterialTheme.typography.titleSmall,
                    color = HexPalette.InkPrimary
                )
                Text(
                    text = if (settings.autoDimSeconds == 0) "Nunca" else "${settings.autoDimSeconds}s",
                    style = HexType.TabularNumeric,
                    color = HexPalette.InkMuted
                )
            }
            Slider(
                value = settings.autoDimSeconds.toFloat(),
                onValueChange = { v ->
                    onUpdateSettings { it.copy(autoDimSeconds = (v.toInt() / 5) * 5) }
                },
                valueRange = 0f..120f,
                colors = SliderDefaults.colors(
                    thumbColor = HexPalette.InkPrimary,
                    activeTrackColor = HexPalette.AccentPrimary,
                    inactiveTrackColor = HexPalette.Surface3
                )
            )
        }

        // Gestures & Delivery
        ObsidianCard {
            Text(
                text = "Gestos e entrega",
                style = HexType.SectionTitle,
                color = HexPalette.InkMuted
            )
            Spacer(Modifier.height(12.dp))

            StudioSwitchItem(
                title = "Salvar cópia no Ctrl+V",
                subtitle = "Mantém uma cópia na área de transferência mesmo ao colar no chat.",
                checked = settings.alwaysCopyClipboard,
                onChecked = { v -> onUpdateSettings { it.copy(alwaysCopyClipboard = v) } }
            )
            Spacer(Modifier.height(14.dp))

            StudioSwitchItem(
                title = "Toque curto trava gravação",
                subtitle = "Segurar usa Push-to-Talk; toque rápido ativa mãos-livres.",
                checked = settings.tapToToggleLock,
                onChecked = { v -> onUpdateSettings { it.copy(tapToToggleLock = v) } }
            )
            Spacer(Modifier.height(14.dp))

            StudioSwitchItem(
                title = "Mostrar apenas em campos de texto",
                subtitle = "Oculta a bolha até você tocar em uma caixa de digitação.",
                checked = settings.onlyShowWhenInputFocused,
                onChecked = { v -> onUpdateSettings { it.copy(onlyShowWhenInputFocused = v) } }
            )
        }

        // Haptics & Sound
        ObsidianCard {
            Text(
                text = "Resposta tátil e som",
                style = HexType.SectionTitle,
                color = HexPalette.InkMuted
            )
            Spacer(Modifier.height(10.dp))

            SegmentedChoiceRow(
                options = HapticStrength.entries.map { it.name to it.label },
                selectedKey = settings.hapticStrength.name,
                onSelect = { name ->
                    val h = runCatching { HapticStrength.valueOf(name) }.getOrDefault(HapticStrength.STRONG)
                    onUpdateSettings { it.copy(hapticStrength = h) }
                    feedback.onRecordingStart(h, playSound = false)
                }
            )

            Spacer(Modifier.height(14.dp))

            StudioSwitchItem(
                title = "Sinais sonoros suaves",
                subtitle = "Tons discretos ao iniciar e finalizar o ditado.",
                checked = settings.soundCues,
                onChecked = { v -> onUpdateSettings { it.copy(soundCues = v) } }
            )

            Spacer(Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TactileActionButton(
                    label = "Testar colado",
                    primary = false,
                    onClick = {
                        previewKey = "CHAT"
                        feedback.onInjectedToChat(settings.hapticStrength, settings.soundCues)
                    },
                    modifier = Modifier.weight(1f)
                )
                TactileActionButton(
                    label = "Testar copiado",
                    primary = false,
                    onClick = {
                        previewKey = "CLIP"
                        feedback.onSavedToClipboard(settings.hapticStrength, settings.soundCues)
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ChoreographyStageCard(
    previewKey: String,
    bubbleSizeDp: Int,
    liveStreamingPreview: Boolean,
    dockedRight: Boolean,
    onSelectPreview: (String) -> Unit
) {
    // Emit simulated bars into a StateFlow so ONLY the leaf waveform strip redraws (0 card recompositions)
    val simulatedBarsFlow = remember {
        MutableStateFlow(FloatArray(11) { 0.35f })
    }

    LaunchedEffect(previewKey) {
        if (previewKey != "PTT") return@LaunchedEffect
        var phaseRad = 0f
        while (isActive) {
            phaseRad += 0.32f
            simulatedBarsFlow.value = FloatArray(11) { idx ->
                (sin(phaseRad + idx * 0.55f) * 0.34f + 0.50f).coerceIn(0.14f, 0.96f)
            }
            delay(65L)
        }
    }

    val previewState: BubbleState = remember(previewKey) {
        when (previewKey) {
            "IDLE" -> BubbleState.Idle
            "PTT" -> BubbleState.Recording(
                locked = false,
                cancelArmed = false,
                lockArmed = false,
                elapsedSeconds = 4
            )
            "PROC" -> BubbleState.Transcribing
            "CHAT" -> BubbleState.Delivered(
                mode = DeliveryMode.INJECTED_TO_CHAT,
                targetLabel = "Chat"
            )
            else -> BubbleState.Delivered(
                mode = DeliveryMode.SAVED_TO_CLIPBOARD,
                targetLabel = "Ctrl+V"
            )
        }
    }

    ObsidianCard(elevated = true) {
        Text(
            text = "Prévia da bolha",
            style = HexType.SectionTitle,
            color = HexPalette.InkMuted
        )

        Spacer(Modifier.height(12.dp))

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(HexPalette.CanvasVoid)
                .padding(12.dp)
        ) {
            HexMorphingPillSurface(
                state = previewState,
                orbSizeDp = bubbleSizeDp,
                barsFlow = simulatedBarsFlow,
                livePreview = if (previewKey == "PTT" && liveStreamingPreview) {
                    "Testando ditado ao vivo..."
                } else {
                    ""
                },
                micMuted = false,
                dockedRight = dockedRight,
                onLockedCancel = {},
                onLockedFinish = {}
            )
        }

        Spacer(Modifier.height(12.dp))

        SegmentedChoiceRow(
            options = listOf(
                "IDLE" to "Orbe",
                "PTT" to "Voz",
                "PROC" to "Refino",
                "CHAT" to "Colado",
                "CLIP" to "Copiado"
            ),
            selectedKey = previewKey,
            onSelect = onSelectPreview
        )
    }
}

@Composable
private fun StudioSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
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
            onCheckedChange = onChecked,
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

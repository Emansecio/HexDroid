package io.emansec.hex.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.TouchApp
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.emansec.hex.asr.ModelEngineState
import io.emansec.hex.data.HexSettings
import io.emansec.hex.service.PermissionSnapshot
import io.emansec.hex.ui.bubble.HexRuneMark
import io.emansec.hex.ui.bubble.HexRuneVisualMode
import io.emansec.hex.ui.components.ObsidianCard
import io.emansec.hex.ui.components.QuietStatusBadge
import io.emansec.hex.ui.components.SegmentedChoiceRow
import io.emansec.hex.ui.components.TactileActionButton
import io.emansec.hex.ui.theme.HexPalette

@Composable
fun HomeSetupScreen(
    permissions: PermissionSnapshot,
    settings: HexSettings,
    engineState: ModelEngineState,
    bubbleAttached: Boolean,
    onToggleBubble: (Boolean) -> Unit,
    onChangeLanguage: (String) -> Unit,
    onRequestMic: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onRequestBatteryExemption: () -> Unit
) {
    var sandboxText by remember { mutableStateOf("") }
    var showPermissionsDetail by remember(permissions.fullyConfigured) {
        mutableStateOf(!permissions.fullyConfigured)
    }
    val focusManager = LocalFocusManager.current
    val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp + navBottomPad)
    ) {
        // Primary Control Card
        ObsidianCard(elevated = true) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(HexPalette.CanvasVoid)
                    ) {
                        HexRuneMark(
                            mode = if (engineState is ModelEngineState.Preparing) {
                                HexRuneVisualMode.TRANSCRIBING
                            } else {
                                HexRuneVisualMode.IDLE
                            },
                            size = 24.dp
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bolha de voz",
                            style = MaterialTheme.typography.titleMedium,
                            color = HexPalette.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when (engineState) {
                                is ModelEngineState.Ready -> "Ativa · motor offline pronto"
                                is ModelEngineState.Standby -> if (bubbleAttached) {
                                    "Standby econômico · acorda no toque"
                                } else {
                                    "Motor offline em standby"
                                }
                                is ModelEngineState.Preparing -> engineState.message
                                is ModelEngineState.Error -> engineState.reason
                                ModelEngineState.Idle -> "Preparando motor local..."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }

                Switch(
                    checked = settings.bubbleEnabled,
                    onCheckedChange = onToggleBubble,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = HexPalette.InkPrimary,
                        checkedTrackColor = HexPalette.AccentPrimary,
                        uncheckedThumbColor = HexPalette.InkSubtle,
                        uncheckedTrackColor = HexPalette.Surface3,
                        uncheckedBorderColor = Color.Transparent
                    )
                )
            }

            if (engineState is ModelEngineState.Preparing) {
                Spacer(Modifier.height(12.dp))
                if (engineState.progress != null) {
                    LinearProgressIndicator(
                        progress = { engineState.progress },
                        color = HexPalette.AccentBright,
                        trackColor = HexPalette.Surface3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        color = HexPalette.AccentBright,
                        trackColor = HexPalette.Surface3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            SegmentedChoiceRow(
                options = listOf(
                    "AUTO" to "Auto (PT/EN)",
                    "pt" to "Português",
                    "en" to "English"
                ),
                selectedKey = settings.languageMode,
                onSelect = onChangeLanguage
            )
        }

        // Core Working Sandbox right at the top when configured (progressive disclosure)
        ObsidianCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Testar ditado",
                    style = MaterialTheme.typography.titleMedium,
                    color = HexPalette.InkPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (sandboxText.isNotEmpty()) {
                        Text(
                            text = "Limpar",
                            style = MaterialTheme.typography.labelMedium,
                            color = HexPalette.InkMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { sandboxText = "" }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = "Tirar foco",
                        style = MaterialTheme.typography.labelMedium,
                        color = HexPalette.InkSubtle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { focusManager.clearFocus(force = true) }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = sandboxText,
                onValueChange = { sandboxText = it },
                placeholder = {
                    Text(
                        "Toque aqui e segure a bolha para ditar...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = HexPalette.InkSubtle
                    )
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = HexPalette.InkPrimary),
                minLines = 3,
                maxLines = 5,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HexPalette.AccentPrimary.copy(alpha = 0.65f),
                    unfocusedBorderColor = HexPalette.Hairline,
                    focusedContainerColor = HexPalette.CanvasVoid,
                    unfocusedContainerColor = HexPalette.CanvasVoid,
                    focusedTextColor = HexPalette.InkPrimary,
                    unfocusedTextColor = HexPalette.InkPrimary,
                    cursorColor = HexPalette.AccentBright
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Permissions Section (collapsed cleanly when all 3 are active)
        ObsidianCard(
            modifier = Modifier.animateContentSize(
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
            )
        ) {
            val completedCount = listOf(
                permissions.microphoneGranted,
                permissions.overlayGranted,
                permissions.accessibilityEnabled
            ).count { it }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showPermissionsDetail = !showPermissionsDetail }
            ) {
                Text(
                    text = "Permissões",
                    style = MaterialTheme.typography.titleMedium,
                    color = HexPalette.InkPrimary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuietStatusBadge(
                        label = if (completedCount == 3) "Tudo pronto" else "$completedCount de 3",
                        tint = if (completedCount == 3) HexPalette.EmeraldInjected else HexPalette.AmberClipboard,
                        background = if (completedCount == 3) HexPalette.EmeraldWash else HexPalette.AmberWash,
                        showDot = true
                    )
                    Icon(
                        imageVector = if (showPermissionsDetail) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (showPermissionsDetail) "Recolher permissões" else "Expandir permissões",
                        tint = HexPalette.InkSubtle,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (showPermissionsDetail) {
                Spacer(Modifier.height(14.dp))
                PermissionRowItem(
                    icon = Icons.Rounded.Mic,
                    title = "Microfone",
                    subtitle = "Captura de voz offline",
                    granted = permissions.microphoneGranted,
                    actionLabel = "Permitir",
                    onAction = onRequestMic
                )
                Spacer(Modifier.height(12.dp))
                PermissionRowItem(
                    icon = Icons.Rounded.Layers,
                    title = "Sobrepor apps",
                    subtitle = "Mantém a bolha sobre outros aplicativos",
                    granted = permissions.overlayGranted,
                    actionLabel = "Liberar",
                    onAction = onOpenOverlaySettings
                )
                Spacer(Modifier.height(12.dp))
                PermissionRowItem(
                    icon = Icons.Rounded.TouchApp,
                    title = "Acessibilidade",
                    subtitle = "Digita direto no campo de texto ativo",
                    granted = permissions.accessibilityEnabled,
                    actionLabel = "Ativar",
                    onAction = onOpenAccessibilitySettings
                )

                if (!permissions.accessibilityEnabled) {
                    Spacer(Modifier.height(10.dp))
                    TactileActionButton(
                        label = "Infos do app (permitir restritas)",
                        primary = false,
                        onClick = onOpenAppDetails,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (!permissions.batteryUnrestricted) {
            ObsidianCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BatteryChargingFull,
                        contentDescription = null,
                        tint = HexPalette.InkMuted,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bateria sem restrições",
                            style = MaterialTheme.typography.titleSmall,
                            color = HexPalette.InkPrimary
                        )
                        Text(
                            text = "Evita que o sistema encerre a bolha em segundo plano.",
                            style = MaterialTheme.typography.bodySmall,
                            color = HexPalette.InkSubtle
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                TactileActionButton(
                    label = "Liberar execução contínua",
                    primary = false,
                    onClick = onRequestBatteryExemption,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun PermissionRowItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) HexPalette.EmeraldInjected else HexPalette.InkMuted,
                modifier = Modifier.size(19.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = HexPalette.InkPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = HexPalette.InkSubtle
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Ativo",
                tint = HexPalette.EmeraldInjected,
                modifier = Modifier.size(18.dp)
            )
        } else {
            TactileActionButton(
                label = actionLabel,
                primary = true,
                onClick = onAction
            )
        }
    }
}

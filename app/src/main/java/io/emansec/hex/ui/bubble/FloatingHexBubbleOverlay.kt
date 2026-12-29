package io.emansec.hex.ui.bubble

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.DeliveryMode
import io.emansec.hex.data.HexPreferences
import io.emansec.hex.service.BubbleState
import io.emansec.hex.service.DictationCoordinator
import io.emansec.hex.ui.theme.HexPalette
import io.emansec.hex.ui.theme.HexTheme
import io.emansec.hex.ui.theme.HexType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.hypot

private enum class TouchGesturePhase {
    NONE,
    PENDING_DECISION,
    FREE_DRAG,
    PTT_ACTIVE
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FloatingHexBubbleOverlay(
    preferences: HexPreferences,
    coordinator: DictationCoordinator,
    feedback: HexFeedbackEngine,
    lastInteractionMsFlow: StateFlow<Long>,
    inputFieldFocusedFlow: StateFlow<Boolean>,
    onWake: () -> Unit,
    onDimChanged: (Boolean) -> Unit,
    onBeginFreeDrag: () -> Unit,
    onFreeDragBy: (Float, Float) -> Unit,
    onEndFreeDrag: () -> Unit
) {
    val settings by preferences.settings.collectAsState()
    val state by coordinator.bubbleState.collectAsState()
    val liveText by coordinator.livePreviewText.collectAsState()
    val micMuted by coordinator.micMutedWarning.collectAsState()
    val lastInteractionMs by lastInteractionMsFlow.collectAsState()
    val inputFocused by inputFieldFocusedFlow.collectAsState()

    // Single one-shot auto-dim timer (zero periodic polling wakeups in standby)
    var isAutoDimmed by remember { mutableStateOf(false) }
    LaunchedEffect(state, settings.autoDimSeconds, lastInteractionMs, inputFocused) {
        if (state !is BubbleState.Idle || inputFocused || settings.autoDimSeconds <= 0) {
            if (isAutoDimmed) {
                isAutoDimmed = false
                onDimChanged(false)
            }
            return@LaunchedEffect
        }
        val targetAtMs = lastInteractionMs + settings.autoDimSeconds * 1000L
        val remainingMs = targetAtMs - SystemClock.elapsedRealtime()
        if (remainingMs > 0L) {
            if (isAutoDimmed) {
                isAutoDimmed = false
                onDimChanged(false)
            }
            delay(remainingMs)
        }
        isAutoDimmed = true
        onDimChanged(true)
    }

    if (settings.onlyShowWhenInputFocused && !inputFocused && state is BubbleState.Idle) {
        return
    }

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var isFingerPressed by remember { mutableStateOf(false) }

    val currentSettings by rememberUpdatedState(settings)
    val currentState by rememberUpdatedState(state)

    var phase by remember { mutableStateOf(TouchGesturePhase.NONE) }
    var downRawX by remember { mutableFloatStateOf(0f) }
    var downRawY by remember { mutableFloatStateOf(0f) }
    var pttHoldJob by remember { mutableStateOf<Job?>(null) }

    val dragSlopPx = with(density) { 12.dp.toPx() }
    val cancelThresholdPx = with(density) { 64.dp.toPx() }
    val lockThresholdPx = with(density) { 54.dp.toPx() }

    val isLockedRecording = (state as? BubbleState.Recording)?.locked == true

    // Keep as State<Float> so reads occur strictly in Draw phase (graphicsLayer) -> 0 recompositions
    val orbScaleState = animateFloatAsState(
        targetValue = when {
            isFingerPressed && state is BubbleState.Idle -> 0.91f
            isAutoDimmed && state is BubbleState.Idle -> 0.90f
            else -> 1.0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "orb_scale"
    )

    val idleAlphaState = animateFloatAsState(
        targetValue = if (isAutoDimmed) 0.48f else 1.0f,
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "idle_alpha"
    )

    val touchModifier = if (isLockedRecording) {
        Modifier
    } else {
        Modifier.pointerInteropFilter { event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    onWake()
                    isFingerPressed = true
                    downRawX = event.rawX
                    downRawY = event.rawY
                    phase = TouchGesturePhase.PENDING_DECISION
                    feedback.onOrbTouchDown(currentSettings.hapticStrength)

                    pttHoldJob?.cancel()
                    pttHoldJob = scope.launch {
                        delay(80L)
                        if (phase == TouchGesturePhase.PENDING_DECISION) {
                            coordinator.prewarmForTouchDown()
                        }
                        delay(105L)
                        if (phase == TouchGesturePhase.PENDING_DECISION) {
                            phase = TouchGesturePhase.PTT_ACTIVE
                            coordinator.startDictation(lockedInitial = false)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val dist = hypot(dx, dy)

                    when (phase) {
                        TouchGesturePhase.PENDING_DECISION -> {
                            if (dist > dragSlopPx) {
                                pttHoldJob?.cancel()
                                phase = TouchGesturePhase.FREE_DRAG
                                onBeginFreeDrag()
                                onFreeDragBy(dx, dy)
                            }
                        }
                        TouchGesturePhase.FREE_DRAG -> {
                            onFreeDragBy(dx, dy)
                        }
                        TouchGesturePhase.PTT_ACTIVE -> {
                            val inwardDx = if (currentSettings.dockedRight) -dx else dx
                            val upwardDy = -dy
                            val cancelArmed = inwardDx > cancelThresholdPx && inwardDx >= upwardDy
                            val lockArmed = !cancelArmed && upwardDy > lockThresholdPx
                            coordinator.updatePttGestureAffordance(
                                cancelArmed = cancelArmed,
                                lockArmed = lockArmed
                            )
                        }
                        TouchGesturePhase.NONE -> Unit
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isFingerPressed = false
                    pttHoldJob?.cancel()
                    val finishedPhase = phase
                    phase = TouchGesturePhase.NONE

                    when (finishedPhase) {
                        TouchGesturePhase.FREE_DRAG -> {
                            onEndFreeDrag()
                        }
                        TouchGesturePhase.PTT_ACTIVE -> {
                            val rec = currentState as? BubbleState.Recording
                            when {
                                event.actionMasked == MotionEvent.ACTION_CANCEL || rec?.cancelArmed == true -> {
                                    coordinator.cancelActiveRecording()
                                }
                                rec?.lockArmed == true -> {
                                    coordinator.lockActiveRecording()
                                }
                                else -> {
                                    coordinator.finishAndDeliver()
                                }
                            }
                        }
                        TouchGesturePhase.PENDING_DECISION -> {
                            if (event.actionMasked == MotionEvent.ACTION_UP) {
                                if (currentSettings.tapToToggleLock) {
                                    coordinator.startDictation(lockedInitial = true)
                                } else {
                                    coordinator.startDictation(lockedInitial = false)
                                    coordinator.finishAndDeliver()
                                }
                            }
                        }
                        TouchGesturePhase.NONE -> Unit
                    }
                    true
                }

                else -> false
            }
        }
    }

    HexTheme {
        HexMorphingPillSurface(
            state = state,
            orbSizeDp = settings.bubbleSizeDp,
            barsFlow = coordinator.waveformBars,
            livePreview = if (settings.liveStreamingPreview) liveText else "",
            micMuted = micMuted,
            dockedRight = settings.dockedRight,
            onLockedCancel = { coordinator.cancelActiveRecording() },
            onLockedFinish = { coordinator.finishAndDeliver() },
            modifier = touchModifier.graphicsLayer {
                val s = orbScaleState.value
                scaleX = s
                scaleY = s
                alpha = idleAlphaState.value
            }
        )
    }
}

@Composable
fun HexMorphingPillSurface(
    state: BubbleState,
    orbSizeDp: Int,
    barsFlow: StateFlow<FloatArray>? = null,
    staticBars: FloatArray? = null,
    livePreview: String,
    micMuted: Boolean,
    dockedRight: Boolean,
    onLockedCancel: () -> Unit,
    onLockedFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Circular orb for Idle, Transcribing, and Chat-Injected confirmation (zero bulky banner!)
    val isCircularOrb = state is BubbleState.Idle ||
        state is BubbleState.Transcribing ||
        (state is BubbleState.Delivered && state.mode == DeliveryMode.INJECTED_TO_CHAT)

    val showPreviewRow = state is BubbleState.Recording &&
        livePreview.isNotBlank() && !state.cancelArmed && !state.lockArmed

    val targetWidth by animateDpAsState(
        targetValue = when (state) {
            is BubbleState.Idle -> orbSizeDp.dp
            is BubbleState.Transcribing -> orbSizeDp.dp
            is BubbleState.Recording -> when {
                state.locked && showPreviewRow -> 268.dp
                state.locked -> 244.dp
                showPreviewRow -> 252.dp
                else -> 216.dp
            }
            is BubbleState.Delivered -> if (state.mode == DeliveryMode.INJECTED_TO_CHAT) {
                orbSizeDp.dp
            } else {
                108.dp
            }
            is BubbleState.Notice -> 136.dp
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pill_width"
    )

    val targetHeight by animateDpAsState(
        targetValue = when (state) {
            is BubbleState.Idle -> orbSizeDp.dp
            is BubbleState.Transcribing -> orbSizeDp.dp
            is BubbleState.Recording -> if (showPreviewRow) 74.dp else 46.dp
            is BubbleState.Delivered -> if (state.mode == DeliveryMode.INJECTED_TO_CHAT) {
                orbSizeDp.dp
            } else {
                38.dp
            }
            is BubbleState.Notice -> 38.dp
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pill_height"
    )

    val rimColor by animateColorAsState(
        targetValue = when (state) {
            is BubbleState.Idle -> HexPalette.SpecularTop
            is BubbleState.Recording -> when {
                state.cancelArmed -> HexPalette.CrimsonBorder
                state.lockArmed || state.locked -> HexPalette.AccentBright.copy(alpha = 0.72f)
                else -> HexPalette.AccentPrimary.copy(alpha = 0.58f)
            }
            is BubbleState.Transcribing -> HexPalette.AccentBright.copy(alpha = 0.52f)
            is BubbleState.Delivered -> if (state.mode == DeliveryMode.INJECTED_TO_CHAT) {
                HexPalette.EmeraldBorder
            } else {
                HexPalette.HairlineStrong
            }
            is BubbleState.Notice -> if (state.isError) HexPalette.CrimsonBorder else HexPalette.HairlineStrong
        },
        animationSpec = tween(160),
        label = "rim_color"
    )

    val washColor by animateColorAsState(
        targetValue = when (state) {
            is BubbleState.Recording -> if (state.cancelArmed) HexPalette.CrimsonWash else Color.Transparent
            is BubbleState.Notice -> if (state.isError) HexPalette.CrimsonWash else Color.Transparent
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "wash_color"
    )

    val cornerRadius by animateDpAsState(
        targetValue = if (showPreviewRow) 21.dp else 28.dp,
        animationSpec = tween(150),
        label = "pill_corner"
    )
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(targetWidth)
            .height(targetHeight)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        HexPalette.GlassObsidian,
                        HexPalette.GlassObsidianDeep
                    )
                )
            )
            .then(if (washColor != Color.Transparent) Modifier.background(washColor) else Modifier)
            .border(
                width = 0.75.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        rimColor,
                        rimColor.copy(alpha = (rimColor.alpha * 0.35f).coerceAtLeast(0.06f))
                    )
                ),
                shape = shape
            )
            .padding(horizontal = if (isCircularOrb) 0.dp else 14.dp)
    ) {
        when (state) {
            is BubbleState.Idle -> {
                HexRuneMark(
                    mode = HexRuneVisualMode.IDLE,
                    size = (orbSizeDp * 0.54f).dp
                )
            }

            is BubbleState.Transcribing -> {
                HexRuneMark(
                    mode = HexRuneVisualMode.TRANSCRIBING,
                    size = (orbSizeDp * 0.54f).dp
                )
            }

            is BubbleState.Recording -> {
                Column(
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.Start
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RecordingRuneSlot(
                            cancelArmed = state.cancelArmed,
                            barsFlow = barsFlow,
                            staticBars = staticBars
                        )

                        when {
                            state.cancelArmed -> {
                                Text(
                                    text = "Solte para cancelar",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = HexPalette.CrimsonCancel,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            state.lockArmed -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = "Travar gravação",
                                        tint = HexPalette.AccentBright,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = "Solte para travar",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = HexPalette.AccentBright,
                                        maxLines = 1
                                    )
                                }
                            }
                            micMuted -> {
                                Text(
                                    text = "Mic silenciado",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = HexPalette.AmberClipboard,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            else -> {
                                LiveAudioWaveformStrip(
                                    barsFlow = barsFlow,
                                    staticBars = staticBars,
                                    accentColor = HexPalette.AccentBright,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(22.dp)
                                )
                            }
                        }

                        Text(
                            text = formatDurationMmSs(state.elapsedSeconds),
                            style = HexType.TabularNumeric,
                            color = HexPalette.InkMuted
                        )

                        if (state.locked) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(HexPalette.Surface3)
                                    .clickable(onClick = onLockedCancel)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Cancelar ditado",
                                    tint = HexPalette.InkMuted,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(HexPalette.InkPrimary)
                                    .clickable(onClick = onLockedFinish)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Finalizar e colar",
                                    tint = HexPalette.CanvasVoid,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = showPreviewRow,
                        enter = fadeIn(tween(110)),
                        exit = fadeOut(tween(80))
                    ) {
                        val tailPreview = remember(livePreview) { formatLiveTailPreview(livePreview) }
                        Column {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .widthIn(min = 180.dp, max = 240.dp)
                                    .height(0.75.dp)
                                    .background(HexPalette.Hairline)
                            )
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = tailPreview,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFFE4E4E7),
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.widthIn(max = 240.dp)
                            )
                        }
                    }
                }
            }

            is BubbleState.Delivered -> {
                if (state.mode == DeliveryMode.INJECTED_TO_CHAT) {
                    // Minimal serene emerald check inside the compact orb (zero text bloat)
                    HexRuneMark(
                        mode = HexRuneVisualMode.SUCCESS_CHECK,
                        size = (orbSizeDp * 0.44f).dp
                    )
                } else {
                    // Sleek compact micro-pill only when saved to clipboard (no chat field open)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        HexRuneMark(
                            mode = HexRuneVisualMode.CLIPBOARD_SAVED,
                            size = 16.dp
                        )
                        Text(
                            text = "Copiado",
                            style = MaterialTheme.typography.labelMedium,
                            color = HexPalette.InkPrimary,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            is BubbleState.Notice -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (state.isError) {
                        HexRuneMark(
                            mode = HexRuneVisualMode.ERROR_CANCEL,
                            size = 15.dp
                        )
                    }
                    Text(
                        text = state.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.isError) HexPalette.CrimsonCancel else HexPalette.InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Leaf-scoped audio energy collector so 12.5 Hz audio ticks never recompose parent pill layout. */
@Composable
private fun RecordingRuneSlot(
    cancelArmed: Boolean,
    barsFlow: StateFlow<FloatArray>?,
    staticBars: FloatArray?
) {
    val liveBarsState = barsFlow?.collectAsState()
    HexRuneMark(
        mode = if (cancelArmed) HexRuneVisualMode.ERROR_CANCEL else HexRuneVisualMode.RECORDING,
        voiceEnergyProvider = {
            val arr = liveBarsState?.value ?: staticBars
            if (arr == null || arr.isEmpty()) {
                0f
            } else {
                var sum = 0f
                for (i in arr.indices) sum += arr[i]
                sum / arr.size
            }
        },
        size = 22.dp
    )
}

/** Leaf-scoped waveform drawn via drawBehind (no extra Canvas node; 0 parent recompositions). */
@Composable
private fun LiveAudioWaveformStrip(
    barsFlow: StateFlow<FloatArray>?,
    staticBars: FloatArray?,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val liveBarsState = barsFlow?.collectAsState()
    Spacer(
        modifier = modifier.drawBehind {
            val bars = liveBarsState?.value ?: staticBars
            if (bars == null || bars.isEmpty()) return@drawBehind
            val count = bars.size
            val barWidth = 2.4.dp.toPx()
            val totalBarsWidth = count * barWidth
            val gap = ((size.width - totalBarsWidth) / (count - 1).coerceAtLeast(1))
                .coerceAtLeast(1.8.dp.toPx())
            val actualTotal = count * barWidth + (count - 1) * gap
            val startX = ((size.width - actualTotal) / 2f).coerceAtLeast(0f)
            val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

            for (i in 0 until count) {
                val level = bars[i].coerceIn(0.10f, 1.0f)
                val barH = (size.height * level).coerceAtLeast(3.5.dp.toPx())
                val x = startX + i * (barWidth + gap)
                val y = (size.height - barH) / 2f
                drawRoundRect(
                    color = accentColor.copy(alpha = (0.45f + level * 0.55f).coerceIn(0.45f, 1f)),
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = corner
                )
            }
        }
    )
}

private fun formatLiveTailPreview(raw: String, maxChars: Int = 32): String {
    val clean = raw.replace('\n', ' ').replace(Regex(" {2,}"), " ").trim()
    if (clean.length <= maxChars) return clean
    val window = clean.takeLast(maxChars - 1)
    val firstSpace = window.indexOf(' ')
    val clipped = if (firstSpace in 1..(window.length / 2)) {
        window.substring(firstSpace + 1)
    } else {
        window
    }
    return "…$clipped"
}

private fun formatDurationMmSs(totalSec: Int): String {
    val clamped = totalSec.coerceAtLeast(0)
    val mins = clamped / 60
    val secs = clamped % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

package io.emansec.hex.ui.bubble

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.content.res.ResourcesCompat
import io.emansec.hex.R
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.DeliveryMode
import io.emansec.hex.data.HexPreferences
import io.emansec.hex.data.HexSettings
import io.emansec.hex.service.BubbleState
import io.emansec.hex.service.DictationCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ultra-lightweight native Android View hosting the always-on floating Hex orb and recording pill.
 *
 * Replaces ComposeView inside the 24/7 WindowManager overlay so standby incurs:
 * - 0 Compose Recomposer / SlotTable / Material3 / ViewModelStore allocations
 * - 0 persistent Vulkan / Skia HWUI GPU contexts (when Application hardwareAccelerated=false)
 * - 0 frames/sec in IDLE (all animators cancelled outside RECORDING / TRANSCRIBING)
 */
@SuppressLint("ViewConstructor")
class HexBubbleOverlayView(
    context: Context,
    private val preferences: HexPreferences,
    private val coordinator: DictationCoordinator,
    private val feedback: HexFeedbackEngine,
    private val lastInteractionMsFlow: StateFlow<Long>,
    private val inputFieldFocusedFlow: StateFlow<Boolean>,
    private val onWake: () -> Unit,
    private val onDimChanged: (Boolean) -> Unit,
    private val onBeginFreeDrag: () -> Unit,
    private val onFreeDragBy: (Float, Float) -> Unit,
    private val onEndFreeDrag: () -> Unit
) : View(context) {

    private enum class GesturePhase {
        NONE,
        PENDING_DECISION,
        FREE_DRAG,
        PTT_ACTIVE
    }

    // Palette matching HexPalette ARGB constants 1:1
    private companion object {
        const val COLOR_CANVAS_VOID = 0xFF0A0A0B.toInt()
        const val COLOR_SURFACE_3 = 0xFF26262B.toInt()
        const val COLOR_GLASS_TOP = 0xF2141417.toInt()
        const val COLOR_GLASS_BOTTOM = 0xFA0D0D10.toInt()
        const val COLOR_SPECULAR_TOP = 0x26FFFFFF
        const val COLOR_HAIRLINE_STRONG = 0x24FFFFFF

        const val COLOR_INK_PRIMARY = 0xFFF4F4F5.toInt()
        const val COLOR_INK_PREVIEW = 0xFFE4E4E7.toInt()
        const val COLOR_INK_MUTED = 0xFFA1A1AA.toInt()
        const val COLOR_INK_SUBTLE = 0xFF71717A.toInt()
        const val COLOR_DIVIDER_SUBTLE = 0x14FFFFFF

        const val COLOR_ACCENT_PRIMARY = 0xFF6E7BF2.toInt()
        const val COLOR_ACCENT_BRIGHT = 0xFF9AA4FF.toInt()
        const val COLOR_VIOLET_POLISH = 0xFFA78BFA.toInt()

        const val COLOR_EMERALD = 0xFF34D399.toInt()
        const val COLOR_EMERALD_BORDER = 0x5234D399
        const val COLOR_AMBER = 0xFFFBBF24.toInt()
        const val COLOR_CRIMSON = 0xFFFB7185.toInt()
        const val COLOR_CRIMSON_BORDER = 0x59FB7185
        const val COLOR_CRIMSON_WASH = 0x1FFB7185

        val HEX_COS = FloatArray(6) { i -> cos((-90.0 + i * 60.0) * (PI / 180.0)).toFloat() }
        val HEX_SIN = FloatArray(6) { i -> sin((-90.0 + i * 60.0) * (PI / 180.0)).toFloat() }
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    // Cached Inter Variable fonts (loaded once, zero allocations in onDraw)
    private val fontRegular: Typeface
    private val fontMedium: Typeface

    // Pre-allocated paints & geometry
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val washPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }
    private val runeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val runeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val buttonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val buttonIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(1.75f)
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
        color = COLOR_DIVIDER_SUBTLE
    }
    private val labelTextPaint: TextPaint
    private val timerTextPaint: TextPaint
    private val previewTextPaint: TextPaint

    private val pillRect = RectF()
    private val barRect = RectF()
    private val hexPath = Path()
    private val glyphPath = Path()
    private val cancelBtnRect = RectF()
    private val finishBtnRect = RectF()

    private var cachedBgHeight = -1f
    private var cachedRimHeight = -1f
    private var cachedRimColor = 0
    private var cachedPreviewFadeLeft = -1f
    private var previewFadeShader: LinearGradient? = null

    // Live reactive state mirrored from flows
    private var settings: HexSettings = preferences.settings.value
    private var bubbleState: BubbleState = coordinator.bubbleState.value
    private var livePreviewRaw: String = ""
    private var livePreviewClean: String = ""
    private var micMuted: Boolean = false
    private var targetWaveformBars: FloatArray = FloatArray(11) { 0.14f }
    private var displayedWaveformBars: FloatArray = FloatArray(11) { 0.14f }
    private var lastInteractionMs: Long = lastInteractionMsFlow.value
    private var inputFieldFocused: Boolean = inputFieldFocusedFlow.value
    private var isAutoDimmed: Boolean = false
    private var isFingerPressed: Boolean = false

    // Animated dimensions & visual state
    private var curWidthPx: Float = dp(settings.bubbleSizeDp.toFloat())
    private var curHeightPx: Float = dp(settings.bubbleSizeDp.toFloat())
    private var targetWidthPx: Float = curWidthPx
    private var targetHeightPx: Float = curHeightPx
    private var orbScale: Float = 1f
    private var idleAlpha: Float = 1f
    private var orbitalDeg: Float = 0f
    private var breathePhase: Float = 1f

    private var sizeAnimator: ValueAnimator? = null
    private var scaleAnimator: ValueAnimator? = null
    private var alphaAnimator: ValueAnimator? = null
    private var loopAnimator: ValueAnimator? = null

    // Touch gesture state machine
    private var gesturePhase = GesturePhase.NONE
    private var downRawX = 0f
    private var downRawY = 0f
    private val dragSlopPx = dp(12f)
    private val cancelThresholdPx = dp(64f)
    private val lockThresholdPx = dp(54f)

    // Coroutine lifecycle strictly bound to window attachment
    private var viewScope: CoroutineScope? = null
    private var pttHoldJob: Job? = null
    private var autoDimJob: Job? = null

    init {
        fontRegular = loadInterVariableTypeface(weight = 460, opsz = 14)
        fontMedium = loadInterVariableTypeface(weight = 560, opsz = 14)

        labelTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = fontMedium
            textSize = sp(12.2f)
            color = COLOR_INK_PRIMARY
            letterSpacing = -0.01f
        }
        timerTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = fontMedium
            textSize = sp(12f)
            color = COLOR_INK_MUTED
            fontFeatureSettings = "tnum, cv01"
            letterSpacing = -0.01f
        }
        previewTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = fontRegular
            textSize = sp(13f)
            color = COLOR_INK_PREVIEW
            letterSpacing = -0.012f
        }

        isClickable = true
        isFocusable = false
    }

    private fun loadInterVariableTypeface(weight: Int, opsz: Int): Typeface {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val font = Font.Builder(context.resources, R.font.inter_variable)
                    .setFontVariationSettings("'wght' $weight, 'opsz' $opsz")
                    .build()
                return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).build()
            }
        }
        val fallback = runCatching {
            ResourcesCompat.getFont(context, R.font.inter_variable)
        }.getOrNull() ?: Typeface.SANS_SERIF
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(fallback, weight, false)
        } else {
            fallback
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        viewScope = scope

        scope.launch {
            preferences.settings.collect { next ->
                val sizeChanged = next.bubbleSizeDp != settings.bubbleSizeDp ||
                    next.liveStreamingPreview != settings.liveStreamingPreview
                val dimChanged = next.autoDimSeconds != settings.autoDimSeconds
                settings = next
                updateVisibilityForInputFocus()
                updatePreviewTail()
                if (sizeChanged) animateToTargetDimensions()
                if (dimChanged) rescheduleAutoDim()
                invalidate()
            }
        }
        scope.launch {
            coordinator.bubbleState.collect { next ->
                bubbleState = next
                updateVisibilityForInputFocus()
                animateToTargetDimensions()
                syncLoopAnimator()
                rescheduleAutoDim()
                animateOrbScale()
                invalidate()
            }
        }
        scope.launch {
            coordinator.livePreviewText.collect { text ->
                if (livePreviewRaw == text) return@collect
                livePreviewRaw = text
                val hadPreview = livePreviewClean.isNotEmpty()
                updatePreviewTail()
                val hasPreview = livePreviewClean.isNotEmpty()
                if (bubbleState is BubbleState.Recording) {
                    if (hadPreview != hasPreview) {
                        animateToTargetDimensions()
                    }
                    invalidate()
                }
            }
        }
        scope.launch {
            coordinator.micMutedWarning.collect { muted ->
                if (micMuted == muted) return@collect
                micMuted = muted
                if (bubbleState is BubbleState.Recording) invalidate()
            }
        }
        scope.launch {
            coordinator.waveformBars.collect { bars ->
                targetWaveformBars = bars
                if (bubbleState is BubbleState.Recording) {
                    invalidate()
                }
            }
        }
        scope.launch {
            lastInteractionMsFlow.collect { ts ->
                lastInteractionMs = ts
                rescheduleAutoDim()
            }
        }
        scope.launch {
            inputFieldFocusedFlow.collect { focused ->
                inputFieldFocused = focused
                updateVisibilityForInputFocus()
                rescheduleAutoDim()
            }
        }

        updateVisibilityForInputFocus()
        animateToTargetDimensions(immediate = true)
        syncLoopAnimator()
        rescheduleAutoDim()
    }

    override fun onDetachedFromWindow() {
        pttHoldJob?.cancel()
        pttHoldJob = null
        autoDimJob?.cancel()
        autoDimJob = null
        sizeAnimator?.cancel()
        sizeAnimator = null
        scaleAnimator?.cancel()
        scaleAnimator = null
        alphaAnimator?.cancel()
        alphaAnimator = null
        loopAnimator?.cancel()
        loopAnimator = null
        viewScope?.cancel()
        viewScope = null
        super.onDetachedFromWindow()
    }

    private fun updatePreviewTail() {
        val visible = if (settings.liveStreamingPreview) livePreviewRaw else ""
        livePreviewClean = if (visible.isBlank()) {
            ""
        } else {
            formatLiveCleanPreview(coordinator.formatLivePreview(visible))
        }
    }

    private fun updateVisibilityForInputFocus() {
        val hide = settings.onlyShowWhenInputFocused && !inputFieldFocused && bubbleState is BubbleState.Idle
        val desired = if (hide) GONE else VISIBLE
        if (visibility != desired) {
            visibility = desired
        }
    }

    private fun rescheduleAutoDim() {
        autoDimJob?.cancel()
        autoDimJob = null

        val state = bubbleState
        if (state !is BubbleState.Idle || inputFieldFocused || settings.autoDimSeconds <= 0) {
            setAutoDimmed(false)
            return
        }
        val targetAtMs = lastInteractionMs + settings.autoDimSeconds * 1000L
        val remainingMs = targetAtMs - SystemClock.elapsedRealtime()
        if (remainingMs <= 0L) {
            setAutoDimmed(true)
            return
        }
        setAutoDimmed(false)
        autoDimJob = viewScope?.launch {
            delay(remainingMs)
            if (bubbleState is BubbleState.Idle && !inputFieldFocused && settings.autoDimSeconds > 0) {
                setAutoDimmed(true)
            }
        }
    }

    private fun setAutoDimmed(dimmed: Boolean) {
        if (isAutoDimmed == dimmed) return
        isAutoDimmed = dimmed
        onDimChanged(dimmed)
        animateOrbScale()
        alphaAnimator?.cancel()
        val startA = idleAlpha
        val targetA = if (dimmed) 0.48f else 1.0f
        alphaAnimator = ValueAnimator.ofFloat(startA, targetA).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                idleAlpha = it.animatedValue as Float
                alpha = idleAlpha
            }
            start()
        }
    }

    private fun animateOrbScale() {
        val target = when {
            isFingerPressed && bubbleState is BubbleState.Idle -> 0.91f
            isAutoDimmed && bubbleState is BubbleState.Idle -> 0.90f
            else -> 1.0f
        }
        scaleAnimator?.cancel()
        if (kotlin.math.abs(orbScale - target) < 0.005f) {
            orbScale = target
            invalidate()
            return
        }
        scaleAnimator = ValueAnimator.ofFloat(orbScale, target).apply {
            duration = 160L
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener {
                orbScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateToTargetDimensions(immediate: Boolean = false) {
        val orbPx = dp(settings.bubbleSizeDp.toFloat())
        val (newW, newH) = when (val st = bubbleState) {
            is BubbleState.Idle -> orbPx to orbPx
            is BubbleState.Transcribing -> orbPx to orbPx
            is BubbleState.Recording -> {
                val showPreview = livePreviewClean.isNotEmpty() && !st.cancelArmed && !st.lockArmed
                val w = when {
                    st.locked && showPreview -> dp(268f)
                    st.locked -> dp(244f)
                    showPreview -> dp(252f)
                    else -> dp(216f)
                }
                val h = dp(if (showPreview) 74f else 46f)
                w to h
            }
            is BubbleState.Delivered -> if (st.mode == DeliveryMode.INJECTED_TO_CHAT) {
                orbPx to orbPx
            } else {
                dp(108f) to dp(38f)
            }
            is BubbleState.Notice -> dp(136f) to dp(38f)
        }

        if (kotlin.math.abs(targetWidthPx - newW) < 0.5f &&
            kotlin.math.abs(targetHeightPx - newH) < 0.5f &&
            !immediate
        ) {
            return
        }
        targetWidthPx = newW
        targetHeightPx = newH
        sizeAnimator?.cancel()

        if (immediate) {
            curWidthPx = newW
            curHeightPx = newH
            requestLayout()
            invalidate()
            return
        }

        val startW = curWidthPx
        val startH = curHeightPx
        val expanding = newW > startW || newH > startH
        sizeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expanding) 170L else 140L
            interpolator = if (expanding) OvershootInterpolator(0.42f) else DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                curWidthPx = (startW + (newW - startW) * f).coerceAtLeast(dp(34f))
                curHeightPx = (startH + (newH - startH) * f).coerceAtLeast(dp(34f))
                requestLayout()
                invalidate()
            }
            start()
        }
    }

    private fun syncLoopAnimator() {
        val active = bubbleState is BubbleState.Recording || bubbleState is BubbleState.Transcribing
        if (!active) {
            loopAnimator?.cancel()
            loopAnimator = null
            orbitalDeg = 0f
            breathePhase = 1f
            for (i in displayedWaveformBars.indices) displayedWaveformBars[i] = 0.14f
            return
        }
        if (loopAnimator?.isRunning == true) return

        var lastFrameMs = SystemClock.elapsedRealtime()
        loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = SystemClock.elapsedRealtime()
                val dt = ((now - lastFrameMs).coerceIn(1L, 64L)) / 1000f
                lastFrameMs = now

                // Smooth 120 Hz waveform interpolation between 12.5 Hz audio meter chunks
                val ease = 1f - exp(-dt * 24f)
                val target = targetWaveformBars
                val n = minOf(displayedWaveformBars.size, target.size)
                for (i in 0 until n) {
                    displayedWaveformBars[i] += (target[i] - displayedWaveformBars[i]) * ease
                }

                // Brisk, responsive Hex rune rotation (accelerates subtly with voice energy)
                val energy = if (bubbleState is BubbleState.Recording) averageWaveformEnergy() else 0f
                val degPerSec = if (bubbleState is BubbleState.Transcribing) {
                    420f
                } else {
                    155f + energy * 185f
                }
                orbitalDeg = (orbitalDeg + degPerSec * dt) % 360f

                val cycleMs = if (bubbleState is BubbleState.Transcribing) 780L else 1100L
                val tRad = (now % cycleMs) / cycleMs.toDouble() * (2.0 * PI)
                breathePhase = 1.0f + 0.055f * sin(tRad).toFloat()
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = curWidthPx.roundToInt().coerceAtLeast(1)
        val h = curHeightPx.roundToInt().coerceAtLeast(1)
        setMeasuredDimension(w, h)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val st = bubbleState
        val isLockedRecording = (st as? BubbleState.Recording)?.locked == true
        if (isLockedRecording) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val slop = dp(6f)
                if (hitRectWithSlop(cancelBtnRect, event.x, event.y, slop)) {
                    coordinator.cancelActiveRecording()
                    return true
                }
                if (hitRectWithSlop(finishBtnRect, event.x, event.y, slop)) {
                    coordinator.finishAndDeliver()
                    return true
                }
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onWake()
                isFingerPressed = true
                animateOrbScale()
                downRawX = event.rawX
                downRawY = event.rawY
                gesturePhase = GesturePhase.PENDING_DECISION
                feedback.onOrbTouchDown(settings.hapticStrength)

                pttHoldJob?.cancel()
                pttHoldJob = viewScope?.launch {
                    delay(80L)
                    if (gesturePhase == GesturePhase.PENDING_DECISION) {
                        coordinator.prewarmForTouchDown()
                    }
                    delay(105L)
                    if (gesturePhase == GesturePhase.PENDING_DECISION) {
                        gesturePhase = GesturePhase.PTT_ACTIVE
                        coordinator.startDictation(lockedInitial = false)
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                val dist = hypot(dx, dy)

                when (gesturePhase) {
                    GesturePhase.PENDING_DECISION -> {
                        if (dist > dragSlopPx) {
                            pttHoldJob?.cancel()
                            gesturePhase = GesturePhase.FREE_DRAG
                            onBeginFreeDrag()
                            onFreeDragBy(dx, dy)
                        }
                    }
                    GesturePhase.FREE_DRAG -> {
                        onFreeDragBy(dx, dy)
                    }
                    GesturePhase.PTT_ACTIVE -> {
                        val inwardDx = if (settings.dockedRight) -dx else dx
                        val upwardDy = -dy
                        val cancelArmed = inwardDx > cancelThresholdPx && inwardDx >= upwardDy
                        val lockArmed = !cancelArmed && upwardDy > lockThresholdPx
                        coordinator.updatePttGestureAffordance(
                            cancelArmed = cancelArmed,
                            lockArmed = lockArmed
                        )
                    }
                    GesturePhase.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isFingerPressed = false
                animateOrbScale()
                pttHoldJob?.cancel()
                val finishedPhase = gesturePhase
                gesturePhase = GesturePhase.NONE

                when (finishedPhase) {
                    GesturePhase.FREE_DRAG -> {
                        onEndFreeDrag()
                    }
                    GesturePhase.PTT_ACTIVE -> {
                        val rec = bubbleState as? BubbleState.Recording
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
                    GesturePhase.PENDING_DECISION -> {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            if (settings.tapToToggleLock) {
                                coordinator.startDictation(lockedInitial = true)
                            } else {
                                coordinator.startDictation(lockedInitial = false)
                                coordinator.finishAndDeliver()
                            }
                        }
                    }
                    GesturePhase.NONE -> Unit
                }
                return true
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return

        val saveCount = canvas.save()
        if (orbScale != 1f) {
            canvas.scale(orbScale, orbScale, w / 2f, h / 2f)
        }

        val strokeInset = dp(0.75f)
        pillRect.set(strokeInset, strokeInset, w - strokeInset, h - strokeInset)
        // Use a balanced 22 dp rounded card corner when expanded for 2-row live preview so bottom
        // text is never pinched by oversized semicircle corners; full capsule/circle otherwise.
        val maxCorner = minOf(pillRect.width(), pillRect.height()) / 2f
        val st = bubbleState
        val isTwoRowRecording = st is BubbleState.Recording &&
            livePreviewClean.isNotEmpty() && !st.cancelArmed && !st.lockArmed && h > dp(56f)
        val radius = if (isTwoRowRecording) minOf(maxCorner, dp(21f)) else maxCorner

        // Background obsidian vertical gradient
        if (cachedBgHeight != h) {
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                COLOR_GLASS_TOP, COLOR_GLASS_BOTTOM,
                Shader.TileMode.CLAMP
            )
            cachedBgHeight = h
        }
        canvas.drawRoundRect(pillRect, radius, radius, bgPaint)

        // Optional semantic wash (crimson only on cancel/error)
        val showCrimsonWash = (st is BubbleState.Recording && st.cancelArmed) ||
            (st is BubbleState.Notice && st.isError)
        if (showCrimsonWash) {
            washPaint.color = COLOR_CRIMSON_WASH
            canvas.drawRoundRect(pillRect, radius, radius, washPaint)
        }

        // Specular top rim border
        val rimColor = resolveRimColor(st)
        if (cachedRimHeight != h || cachedRimColor != rimColor) {
            val bottomAlpha = ((Color.alpha(rimColor) * 0.35f).toInt()).coerceAtLeast(15)
            val rimBottom = Color.argb(
                bottomAlpha,
                Color.red(rimColor),
                Color.green(rimColor),
                Color.blue(rimColor)
            )
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                rimColor, rimBottom,
                Shader.TileMode.CLAMP
            )
            cachedRimHeight = h
            cachedRimColor = rimColor
        }
        canvas.drawRoundRect(pillRect, radius, radius, rimPaint)

        // Clip interior content cleanly during size morphs
        glyphPath.rewind()
        glyphPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(glyphPath)

        when (st) {
            is BubbleState.Idle -> {
                val runeSize = dp(settings.bubbleSizeDp * 0.54f)
                drawHexRune(canvas, w / 2f, h / 2f, runeSize, HexRuneVisualMode.IDLE)
            }

            is BubbleState.Transcribing -> {
                val runeSize = dp(settings.bubbleSizeDp * 0.54f)
                drawHexRune(canvas, w / 2f, h / 2f, runeSize, HexRuneVisualMode.TRANSCRIBING)
            }

            is BubbleState.Delivered -> {
                if (st.mode == DeliveryMode.INJECTED_TO_CHAT) {
                    val checkSize = dp(settings.bubbleSizeDp * 0.44f)
                    drawSuccessCheck(canvas, w / 2f, h / 2f, checkSize)
                } else {
                    drawClipboardMicroPill(canvas, w, h)
                }
            }

            is BubbleState.Notice -> {
                drawNoticePill(canvas, w, h, st.label, st.isError)
            }

            is BubbleState.Recording -> {
                drawRecordingPill(canvas, w, h, st)
            }
        }

        canvas.restoreToCount(saveCount)
    }

    private fun resolveRimColor(st: BubbleState): Int = when (st) {
        is BubbleState.Idle -> COLOR_SPECULAR_TOP
        is BubbleState.Recording -> when {
            st.cancelArmed -> COLOR_CRIMSON_BORDER
            st.lockArmed || st.locked -> 0xB89AA4FF.toInt()
            else -> 0x946E7BF2.toInt()
        }
        is BubbleState.Transcribing -> 0x859AA4FF.toInt()
        is BubbleState.Delivered -> if (st.mode == DeliveryMode.INJECTED_TO_CHAT) {
            COLOR_EMERALD_BORDER
        } else {
            COLOR_HAIRLINE_STRONG
        }
        is BubbleState.Notice -> if (st.isError) COLOR_CRIMSON_BORDER else COLOR_HAIRLINE_STRONG
    }

    private fun drawRecordingPill(canvas: Canvas, w: Float, h: Float, st: BubbleState.Recording) {
        val showPreviewRow = livePreviewClean.isNotEmpty() && !st.cancelArmed && !st.lockArmed && h >= dp(58f)
        val padH = dp(14f)
        val topRowCy = if (showPreviewRow) dp(23f) else h * 0.50f

        // Left: 22dp HexRuneMark (or crimson X if cancelArmed)
        val runeSize = dp(22f)
        val runeCx = padH + runeSize / 2f
        if (st.cancelArmed) {
            drawErrorCross(canvas, runeCx, topRowCy, runeSize)
        } else {
            drawHexRune(canvas, runeCx, topRowCy, runeSize, HexRuneVisualMode.RECORDING)
        }

        // Right-anchored elements: locked buttons [X][✓] + MM:SS timer
        var rightEdge = w - padH
        val btnSize = dp(26f)
        val btnGap = dp(6f)
        if (st.locked) {
            val finishLeft = rightEdge - btnSize
            finishBtnRect.set(finishLeft, topRowCy - btnSize / 2f, rightEdge, topRowCy + btnSize / 2f)
            rightEdge = finishLeft - btnGap

            val cancelLeft = rightEdge - btnSize
            cancelBtnRect.set(cancelLeft, topRowCy - btnSize / 2f, rightEdge, topRowCy + btnSize / 2f)
            rightEdge = cancelLeft - dp(8f)

            drawLockedActionButtons(canvas)
        } else {
            cancelBtnRect.setEmpty()
            finishBtnRect.setEmpty()
        }

        val timerStr = formatDurationMmSs(st.elapsedSeconds)
        val timerW = timerTextPaint.measureText(timerStr)
        val timerX = rightEdge - timerW
        val timerBaseline = topRowCy - (timerTextPaint.ascent() + timerTextPaint.descent()) / 2f
        canvas.drawText(timerStr, timerX, timerBaseline, timerTextPaint)

        // Center content between rune and timer
        val centerLeft = padH + runeSize + dp(9f)
        val centerRight = (timerX - dp(9f)).coerceAtLeast(centerLeft + dp(8f))
        val centerAvailW = centerRight - centerLeft

        when {
            st.cancelArmed -> {
                labelTextPaint.color = COLOR_CRIMSON
                val clipped = TextUtils.ellipsize("Solte para cancelar", labelTextPaint, centerAvailW, TextUtils.TruncateAt.END)
                val baseline = topRowCy - (labelTextPaint.ascent() + labelTextPaint.descent()) / 2f
                canvas.drawText(clipped, 0, clipped.length, centerLeft, baseline, labelTextPaint)
            }
            st.lockArmed -> {
                drawTinyLockIcon(canvas, centerLeft + dp(6f), topRowCy, dp(12f), COLOR_ACCENT_BRIGHT)
                labelTextPaint.color = COLOR_ACCENT_BRIGHT
                val textStart = centerLeft + dp(16f)
                val clipped = TextUtils.ellipsize("Solte para travar", labelTextPaint, (centerRight - textStart).coerceAtLeast(0f), TextUtils.TruncateAt.END)
                val baseline = topRowCy - (labelTextPaint.ascent() + labelTextPaint.descent()) / 2f
                canvas.drawText(clipped, 0, clipped.length, textStart, baseline, labelTextPaint)
            }
            micMuted -> {
                labelTextPaint.color = COLOR_AMBER
                val clipped = TextUtils.ellipsize("Mic silenciado", labelTextPaint, centerAvailW, TextUtils.TruncateAt.END)
                val baseline = topRowCy - (labelTextPaint.ascent() + labelTextPaint.descent()) / 2f
                canvas.drawText(clipped, 0, clipped.length, centerLeft, baseline, labelTextPaint)
            }
            else -> {
                drawWaveformBars(canvas, centerLeft, centerRight, topRowCy, dp(20f))
            }
        }

        // Clean bottom live-caption band with hairline divider and soft left-edge fade (zero corner clipping!)
        if (showPreviewRow) {
            val dividerY = dp(42f)
            canvas.drawLine(padH, dividerY, w - padH, dividerY, dividerPaint)

            val previewLeft = padH
            val previewRight = w - padH
            val previewAvail = (previewRight - previewLeft).coerceAtLeast(0f)
            val previewCy = (dividerY + h) * 0.50f - dp(0.5f)
            val baseline = previewCy - (previewTextPaint.ascent() + previewTextPaint.descent()) / 2f
            val textW = previewTextPaint.measureText(livePreviewClean)

            canvas.save()
            canvas.clipRect(previewLeft, dividerY + dp(1f), previewRight, h - dp(4f))
            if (textW <= previewAvail) {
                previewTextPaint.shader = null
                canvas.drawText(livePreviewClean, previewLeft, baseline, previewTextPaint)
            } else {
                // Anchor newest spoken words cleanly at the right edge with a silky left-edge fade
                if (cachedPreviewFadeLeft != previewLeft || previewFadeShader == null) {
                    previewFadeShader = LinearGradient(
                        previewLeft, 0f,
                        previewLeft + dp(26f), 0f,
                        0x00E4E4E7,
                        COLOR_INK_PREVIEW,
                        Shader.TileMode.CLAMP
                    )
                    cachedPreviewFadeLeft = previewLeft
                }
                previewTextPaint.shader = previewFadeShader
                canvas.drawText(livePreviewClean, previewRight - textW, baseline, previewTextPaint)
                previewTextPaint.shader = null
            }
            canvas.restore()
        }
    }

    private fun drawLockedActionButtons(canvas: Canvas) {
        // Cancel button [X]
        buttonFillPaint.color = COLOR_SURFACE_3
        val cr = cancelBtnRect.width() / 2f
        canvas.drawCircle(cancelBtnRect.centerX(), cancelBtnRect.centerY(), cr, buttonFillPaint)
        buttonIconPaint.color = COLOR_INK_MUTED
        val cd = dp(4.5f)
        val ccx = cancelBtnRect.centerX()
        val ccy = cancelBtnRect.centerY()
        canvas.drawLine(ccx - cd, ccy - cd, ccx + cd, ccy + cd, buttonIconPaint)
        canvas.drawLine(ccx + cd, ccy - cd, ccx - cd, ccy + cd, buttonIconPaint)

        // Finish button [✓]
        buttonFillPaint.color = COLOR_INK_PRIMARY
        val fr = finishBtnRect.width() / 2f
        canvas.drawCircle(finishBtnRect.centerX(), finishBtnRect.centerY(), fr, buttonFillPaint)
        buttonIconPaint.color = COLOR_CANVAS_VOID
        val fcx = finishBtnRect.centerX()
        val fcy = finishBtnRect.centerY()
        val s = dp(5.5f)
        glyphPath.rewind()
        glyphPath.moveTo(fcx - s * 0.85f, fcy + s * 0.05f)
        glyphPath.lineTo(fcx - s * 0.20f, fcy + s * 0.72f)
        glyphPath.lineTo(fcx + s * 0.92f, fcy - s * 0.58f)
        canvas.drawPath(glyphPath, buttonIconPaint)
    }

    private fun drawWaveformBars(canvas: Canvas, left: Float, right: Float, cy: Float, maxH: Float) {
        val bars = displayedWaveformBars
        val count = bars.size
        if (count == 0 || right <= left) return
        val availW = right - left
        val barW = dp(2.4f)
        val totalBarsW = count * barW
        val gap = ((availW - totalBarsW) / (count - 1).coerceAtLeast(1)).coerceAtLeast(dp(1.8f))
        val actualTotal = totalBarsW + (count - 1) * gap
        val startX = left + ((availW - actualTotal) / 2f).coerceAtLeast(0f)
        val minBarH = dp(3.5f)
        val cornerR = barW / 2f

        for (i in 0 until count) {
            val level = bars[i].coerceIn(0.10f, 1.0f)
            val barH = (maxH * level).coerceAtLeast(minBarH)
            val x = startX + i * (barW + gap)
            val y = cy - barH / 2f
            val alpha = ((0.45f + level * 0.55f).coerceIn(0.45f, 1f) * 255f).toInt()
            barPaint.color = Color.argb(
                alpha,
                Color.red(COLOR_ACCENT_BRIGHT),
                Color.green(COLOR_ACCENT_BRIGHT),
                Color.blue(COLOR_ACCENT_BRIGHT)
            )
            barRect.set(x, y, x + barW, y + barH)
            canvas.drawRoundRect(barRect, cornerR, cornerR, barPaint)
        }
    }

    private fun drawClipboardMicroPill(canvas: Canvas, w: Float, h: Float) {
        val label = "Copiado"
        labelTextPaint.color = COLOR_INK_PRIMARY
        val iconSize = dp(16f)
        val gap = dp(7f)
        val textW = labelTextPaint.measureText(label)
        val totalW = iconSize + gap + textW
        val startX = (w - totalW) / 2f
        val cy = h / 2f

        drawClipboardGlyph(canvas, startX + iconSize / 2f, cy, iconSize)
        val baseline = cy - (labelTextPaint.ascent() + labelTextPaint.descent()) / 2f
        canvas.drawText(label, startX + iconSize + gap, baseline, labelTextPaint)
    }

    private fun drawNoticePill(canvas: Canvas, w: Float, h: Float, label: String, isError: Boolean) {
        labelTextPaint.color = if (isError) COLOR_CRIMSON else COLOR_INK_MUTED
        val padH = dp(12f)
        val iconSize = if (isError) dp(15f) else 0f
        val gap = if (isError) dp(7f) else 0f
        val maxTextW = (w - padH * 2f - iconSize - gap).coerceAtLeast(0f)
        val clipped = TextUtils.ellipsize(label, labelTextPaint, maxTextW, TextUtils.TruncateAt.END)
        val textW = labelTextPaint.measureText(clipped, 0, clipped.length)
        val totalW = iconSize + gap + textW
        val startX = (w - totalW) / 2f
        val cy = h / 2f

        if (isError) {
            drawErrorCross(canvas, startX + iconSize / 2f, cy, iconSize)
        }
        val baseline = cy - (labelTextPaint.ascent() + labelTextPaint.descent()) / 2f
        canvas.drawText(clipped, 0, clipped.length, startX + iconSize + gap, baseline, labelTextPaint)
    }

    private fun drawHexRune(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        sizePx: Float,
        mode: HexRuneVisualMode
    ) {
        val maxR = (sizePx / 2f) * 0.90f
        val voiceEnergy = if (mode == HexRuneVisualMode.RECORDING) averageWaveformEnergy() else 0f
        val energyBoost = (voiceEnergy * 0.16f).coerceIn(0f, 0.18f)

        val outerScale = when (mode) {
            HexRuneVisualMode.RECORDING -> 1.0f + energyBoost
            HexRuneVisualMode.TRANSCRIBING -> 0.98f
            else -> 1.0f
        }
        val outerColor = when (mode) {
            HexRuneVisualMode.RECORDING -> COLOR_INK_PRIMARY
            HexRuneVisualMode.TRANSCRIBING -> COLOR_ACCENT_BRIGHT
            else -> 0xEB_F4F4F5.toInt()
        }
        val midColor = when (mode) {
            HexRuneVisualMode.RECORDING -> COLOR_ACCENT_BRIGHT
            HexRuneVisualMode.TRANSCRIBING -> COLOR_VIOLET_POLISH
            else -> 0xE0_6E7BF2.toInt()
        }
        val outerRot = when (mode) {
            HexRuneVisualMode.RECORDING -> orbitalDeg * 0.85f
            HexRuneVisualMode.TRANSCRIBING -> orbitalDeg
            else -> 0f
        }
        val midRot = when (mode) {
            HexRuneVisualMode.RECORDING -> -orbitalDeg * 1.35f
            HexRuneVisualMode.TRANSCRIBING -> -orbitalDeg * 1.65f
            else -> 0f
        }

        // Outer hexagon
        canvas.save()
        if (outerRot != 0f) canvas.rotate(outerRot, cx, cy)
        runeStrokePaint.color = outerColor
        runeStrokePaint.strokeWidth = dp(1.85f)
        drawHexagon(canvas, cx, cy, maxR * outerScale, runeStrokePaint)
        canvas.restore()

        // Mid hexagon
        canvas.save()
        if (midRot != 0f) canvas.rotate(midRot, cx, cy)
        runeStrokePaint.color = midColor
        runeStrokePaint.strokeWidth = dp(1.5f)
        drawHexagon(canvas, cx, cy, maxR * 0.64f * (1f + energyBoost * 0.6f), runeStrokePaint)
        canvas.restore()

        // Core filled hexagon
        val coreScale = when (mode) {
            HexRuneVisualMode.RECORDING -> (0.31f + voiceEnergy * 0.13f).coerceIn(0.28f, 0.44f)
            HexRuneVisualMode.TRANSCRIBING -> 0.30f * breathePhase
            else -> 0.30f
        }
        runeFillPaint.color = if (mode == HexRuneVisualMode.RECORDING) COLOR_ACCENT_BRIGHT else COLOR_INK_PRIMARY
        drawHexagon(canvas, cx, cy, maxR * coreScale, runeFillPaint)
    }

    private fun drawHexagon(canvas: Canvas, cx: Float, cy: Float, radius: Float, paint: Paint) {
        hexPath.rewind()
        for (i in 0 until 6) {
            val x = cx + radius * HEX_COS[i]
            val y = cy + radius * HEX_SIN[i]
            if (i == 0) hexPath.moveTo(x, y) else hexPath.lineTo(x, y)
        }
        hexPath.close()
        canvas.drawPath(hexPath, paint)
    }

    private fun drawSuccessCheck(canvas: Canvas, cx: Float, cy: Float, sizePx: Float) {
        val maxR = (sizePx / 2f) * 0.90f
        runeStrokePaint.color = COLOR_EMERALD
        runeStrokePaint.strokeWidth = dp(2.25f)
        glyphPath.rewind()
        glyphPath.moveTo(cx - maxR * 0.44f, cy + maxR * 0.04f)
        glyphPath.lineTo(cx - maxR * 0.12f, cy + maxR * 0.36f)
        glyphPath.lineTo(cx + maxR * 0.48f, cy - maxR * 0.30f)
        canvas.drawPath(glyphPath, runeStrokePaint)
    }

    private fun drawClipboardGlyph(canvas: Canvas, cx: Float, cy: Float, sizePx: Float) {
        val maxR = (sizePx / 2f) * 0.90f
        val w = maxR * 0.72f
        val h = maxR * 0.86f
        runeStrokePaint.color = COLOR_INK_PRIMARY
        runeStrokePaint.strokeWidth = dp(1.75f)
        glyphPath.rewind()
        glyphPath.moveTo(cx - w / 2f, cy - h * 0.34f)
        glyphPath.lineTo(cx + w / 2f, cy - h * 0.34f)
        glyphPath.lineTo(cx + w / 2f, cy + h / 2f)
        glyphPath.lineTo(cx - w / 2f, cy + h / 2f)
        glyphPath.close()
        canvas.drawPath(glyphPath, runeStrokePaint)

        runeStrokePaint.color = COLOR_AMBER
        runeStrokePaint.strokeWidth = dp(2.1f)
        canvas.drawLine(cx - w * 0.24f, cy - h * 0.50f, cx + w * 0.24f, cy - h * 0.50f, runeStrokePaint)
    }

    private fun drawErrorCross(canvas: Canvas, cx: Float, cy: Float, sizePx: Float) {
        val maxR = (sizePx / 2f) * 0.90f
        val d = maxR * 0.36f
        runeStrokePaint.color = COLOR_CRIMSON
        runeStrokePaint.strokeWidth = dp(2.1f)
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, runeStrokePaint)
        canvas.drawLine(cx + d, cy - d, cx - d, cy + d, runeStrokePaint)
    }

    private fun drawTinyLockIcon(canvas: Canvas, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val r = sizePx / 2f
        runeStrokePaint.color = color
        runeStrokePaint.strokeWidth = dp(1.4f)
        barRect.set(cx - r * 0.65f, cy - r * 0.05f, cx + r * 0.65f, cy + r * 0.85f)
        canvas.drawRoundRect(barRect, dp(2f), dp(2f), runeStrokePaint)
        barRect.set(cx - r * 0.42f, cy - r * 0.85f, cx + r * 0.42f, cy + r * 0.15f)
        canvas.drawArc(barRect, 180f, 180f, false, runeStrokePaint)
    }

    private fun averageWaveformEnergy(): Float {
        val arr = displayedWaveformBars
        if (arr.isEmpty()) return 0f
        var sum = 0f
        for (i in arr.indices) sum += arr[i]
        return sum / arr.size
    }

    private fun hitRectWithSlop(rect: RectF, x: Float, y: Float, slop: Float): Boolean {
        if (rect.isEmpty) return false
        return x >= rect.left - slop && x <= rect.right + slop &&
            y >= rect.top - slop && y <= rect.bottom + slop
    }

    private fun formatLiveCleanPreview(raw: String): String {
        val clean = raw.replace('\n', ' ').replace(Regex(" {2,}"), " ").trim()
        return if (clean.length <= 96) clean else clean.takeLast(96)
    }

    private fun formatDurationMmSs(totalSec: Int): String {
        val clamped = totalSec.coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
    }
}

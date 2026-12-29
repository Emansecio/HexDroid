package io.emansec.hex.service

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.HexPreferences
import io.emansec.hex.ui.bubble.HexBubbleOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class OverlayBubbleController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val preferences: HexPreferences,
    private val coordinator: DictationCoordinator,
    private val feedback: HexFeedbackEngine
) {

    private var windowManager: WindowManager? = null
    private var bubbleView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var attachedViaAccessibility: Boolean = false

    private val _isAttached = MutableStateFlow(false)
    val isAttached: StateFlow<Boolean> = _isAttached.asStateFlow()

    private val _lastInteractionMs = MutableStateFlow(SystemClock.elapsedRealtime())
    val lastInteractionMs: StateFlow<Long> = _lastInteractionMs.asStateFlow()

    private val _inputFieldFocused = MutableStateFlow(false)
    val inputFieldFocused: StateFlow<Boolean> = _inputFieldFocused.asStateFlow()

    @Volatile
    var isBubbleDimmed: Boolean = false
        private set

    private var dragStartParamX: Int = 0
    private var dragStartParamY: Int = 0
    private var isFreeDragging: Boolean = false

    init {
        scope.launch {
            preferences.settings
                .map { it.bubbleEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    if (!enabled) {
                        detach()
                    } else {
                        syncAttachment()
                    }
                }
        }
    }

    fun notifyAccessibilityContextChanged(hasFocusedEditable: Boolean) {
        _inputFieldFocused.value = hasFocusedEditable
        if (hasFocusedEditable) {
            wakeBubble()
        }
    }

    fun wakeBubble() {
        isBubbleDimmed = false
        _lastInteractionMs.value = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun syncAttachment() {
        val settings = preferences.settings.value
        if (!settings.bubbleEnabled) {
            detach()
            return
        }

        val a11yService = HexAccessibilityService.activeInstance
        if (a11yService != null) {
            if (_isAttached.value && attachedViaAccessibility) return
            detach()
            attachInternal(
                hostContext = a11yService,
                windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                viaAccessibility = true
            )
            return
        }

        if (Settings.canDrawOverlays(appContext)) {
            if (_isAttached.value && !attachedViaAccessibility) return
            detach()
            attachInternal(
                hostContext = appContext,
                windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                viaAccessibility = false
            )
        } else {
            detach()
        }
    }

    @Synchronized
    fun detach() {
        val view = bubbleView
        val wm = windowManager
        bubbleView = null
        windowManager = null
        layoutParams = null
        attachedViaAccessibility = false
        _isAttached.value = false

        if (view != null && wm != null) {
            runCatching { wm.removeView(view) }
        }
        isBubbleDimmed = false
    }

    private fun attachInternal(
        hostContext: Context,
        windowType: Int,
        viaAccessibility: Boolean
    ) {
        val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val metrics = hostContext.resources.displayMetrics
        val density = metrics.density
        val edgeMarginPx = (8f * density).toInt()
        val settings = preferences.settings.value

        val targetY = ((metrics.heightPixels * settings.verticalFraction).toInt())
            .coerceIn((64f * density).toInt(), (metrics.heightPixels - (120f * density).toInt()))

        val horizGravity = if (settings.dockedRight) Gravity.END else Gravity.START

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            // CRITICAL: FLAG_NOT_FOCUSABLE preserves keyboard & EditText focus in WhatsApp/Telegram/Chrome.
            // Intentionally omits FLAG_HARDWARE_ACCELERATED so the tiny always-on orb does not keep a
            // Vulkan/Skia GPU context alive in standby (Application sets hardwareAccelerated=false).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or horizGravity
            x = edgeMarginPx
            y = targetY
        }

        val view = HexBubbleOverlayView(
            context = hostContext,
            preferences = preferences,
            coordinator = coordinator,
            feedback = feedback,
            lastInteractionMsFlow = lastInteractionMs,
            inputFieldFocusedFlow = inputFieldFocused,
            onWake = { wakeBubble() },
            onDimChanged = { dimmed -> isBubbleDimmed = dimmed },
            onBeginFreeDrag = { beginFreeDrag() },
            onFreeDragBy = { dx, dy -> dragBy(dx, dy) },
            onEndFreeDrag = { finishFreeDragAndSnap() }
        )

        val added = runCatching {
            wm.addView(view, params)
            true
        }.getOrDefault(false)

        if (added) {
            windowManager = wm
            bubbleView = view
            layoutParams = params
            attachedViaAccessibility = viaAccessibility
            _isAttached.value = true
            wakeBubble()
        }
    }

    private fun beginFreeDrag() {
        val wm = windowManager ?: return
        val view = bubbleView ?: return
        val lp = layoutParams ?: return
        val metrics = view.resources.displayMetrics
        val bubbleW = view.width.takeIf { it > 0 } ?: (56 * metrics.density).toInt()

        // Convert Gravity.END anchor to absolute Gravity.START X coordinate for smooth free 2D dragging
        val currentStartX = if ((lp.gravity and Gravity.END) == Gravity.END) {
            (metrics.widthPixels - bubbleW - lp.x).coerceAtLeast(0)
        } else {
            lp.x
        }

        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = currentStartX
        dragStartParamX = lp.x
        dragStartParamY = lp.y
        isFreeDragging = true
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun dragBy(totalDxPx: Float, totalDyPx: Float) {
        if (!isFreeDragging) return
        val wm = windowManager ?: return
        val view = bubbleView ?: return
        val lp = layoutParams ?: return
        val metrics = view.resources.displayMetrics
        val bubbleW = view.width.takeIf { it > 0 } ?: (56 * metrics.density).toInt()
        val bubbleH = view.height.takeIf { it > 0 } ?: (56 * metrics.density).toInt()

        lp.x = (dragStartParamX + totalDxPx.toInt()).coerceIn(0, (metrics.widthPixels - bubbleW).coerceAtLeast(0))
        lp.y = (dragStartParamY + totalDyPx.toInt()).coerceIn(
            (48 * metrics.density).toInt(),
            (metrics.heightPixels - bubbleH - (48 * metrics.density).toInt()).coerceAtLeast(48)
        )
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun finishFreeDragAndSnap() {
        if (!isFreeDragging) return
        isFreeDragging = false
        val wm = windowManager ?: return
        val view = bubbleView ?: return
        val lp = layoutParams ?: return
        val metrics = view.resources.displayMetrics
        val density = metrics.density
        val marginPx = (8f * density).toInt()
        val bubbleW = view.width.takeIf { it > 0 } ?: (56 * density).toInt()

        val centerX = lp.x + bubbleW / 2
        val snapRight = centerX >= metrics.widthPixels / 2
        val targetStartX = if (snapRight) {
            (metrics.widthPixels - bubbleW - marginPx).coerceAtLeast(0)
        } else {
            marginPx
        }

        val startX = lp.x
        val finalYFraction = (lp.y.toFloat() / metrics.heightPixels.toFloat()).coerceIn(0.08f, 0.88f)

        ValueAnimator.ofInt(startX, targetStartX).apply {
            duration = 260L
            interpolator = OvershootInterpolator(1.05f)
            addUpdateListener { anim ->
                val curView = bubbleView ?: return@addUpdateListener
                lp.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(curView, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    val curView = bubbleView ?: return
                    // Lock anchor back to START or END so future pill expansions grow inward smoothly
                    lp.gravity = Gravity.TOP or (if (snapRight) Gravity.END else Gravity.START)
                    lp.x = marginPx
                    runCatching { wm.updateViewLayout(curView, lp) }
                    feedback.onEdgeSnap(preferences.settings.value.hapticStrength)
                    preferences.update {
                        it.copy(
                            dockedRight = snapRight,
                            verticalFraction = finalYFraction
                        )
                    }
                }
            })
            start()
        }
    }
}

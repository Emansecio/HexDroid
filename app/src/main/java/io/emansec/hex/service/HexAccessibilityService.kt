package io.emansec.hex.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import io.emansec.hex.HexApplication

/**
 * Short-lived post-dictation observation state used to automatically detect when the user
 * corrects a misheard word in the active input field before sending.
 */
data class PostDictationCorrectionWatch(
    val targetPackage: String,
    val prefixBeforeCursor: String,
    val suffixAfterCursor: String,
    val injectedText: String,
    val fullInjectedText: String,
    val onCommitEditedSegment: (editedSegment: String) -> Unit
)

class HexAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastPassiveCheckMs: Long = 0L

    @Volatile
    private var activeWatch: PostDictationCorrectionWatch? = null
    private var latestEditedFullText: String? = null
    private var lastCommittedFullText: String? = null
    private var textChangedEnabled: Boolean = false

    private val watchTimeoutRunnable = Runnable {
        stopCorrectionWatch(commitPending = true)
    }

    private val quietCommitRunnable = Runnable {
        commitLatestEditIfAny()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        textChangedEnabled = false
        val app = HexApplication.instance
        app.overlayController.syncAttachment()
        app.overlayController.notifyAccessibilityContextChanged(
            TextInjector.hasFocusedEditableFast(this, eventSource = null)
        )
    }

    /**
     * Dynamically enables TYPE_VIEW_TEXT_CHANGED strictly for a short post-dictation window
     * (default 20 s) and restores the zero-IPC standby mask immediately once the user sends,
     * switches apps, starts a new dictation, turns off the screen, or the window expires.
     */
    fun beginCorrectionWatch(watch: PostDictationCorrectionWatch, windowMs: Long = 20_000L) {
        mainHandler.post {
            stopCorrectionWatchInternal(commitPending = true)
            activeWatch = watch
            latestEditedFullText = null
            lastCommittedFullText = null
            setTextChangedListening(true)
            mainHandler.postDelayed(watchTimeoutRunnable, windowMs)
        }
    }

    fun stopCorrectionWatch(commitPending: Boolean = true) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopCorrectionWatchInternal(commitPending)
        } else {
            mainHandler.post { stopCorrectionWatchInternal(commitPending) }
        }
    }

    private fun stopCorrectionWatchInternal(commitPending: Boolean) {
        mainHandler.removeCallbacks(watchTimeoutRunnable)
        mainHandler.removeCallbacks(quietCommitRunnable)
        if (commitPending) {
            commitLatestEditIfAny()
        }
        activeWatch = null
        latestEditedFullText = null
        lastCommittedFullText = null
        setTextChangedListening(false)
    }

    private fun commitLatestEditIfAny() {
        val watch = activeWatch ?: return
        val editedFull = latestEditedFullText ?: return
        if (editedFull == lastCommittedFullText) return
        lastCommittedFullText = editedFull

        val segment = extractEditedSegment(
            fullEditedText = editedFull,
            prefixBeforeCursor = watch.prefixBeforeCursor,
            suffixAfterCursor = watch.suffixAfterCursor
        )
        if (segment.isNotBlank() && segment != watch.injectedText.trim()) {
            watch.onCommitEditedSegment(segment)
        }
    }

    private fun setTextChangedListening(enable: Boolean) {
        if (textChangedEnabled == enable) return
        val info = serviceInfo ?: return
        val baseMask = AccessibilityEvent.TYPE_VIEW_FOCUSED or
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        info.eventTypes = if (enable) {
            baseMask or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        } else {
            baseMask
        }
        runCatching {
            setServiceInfo(info)
            textChangedEnabled = enable
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val watch = activeWatch
        if (watch != null) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                    handleWatchedTextChanged(event, watch)
                    return
                }
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    val pkg = event.packageName?.toString()
                    if (!pkg.isNullOrBlank() && pkg != watch.targetPackage && pkg != packageName) {
                        stopCorrectionWatchInternal(commitPending = true)
                    }
                }
                else -> Unit
            }
        }

        val app = HexApplication.instance
        val onlyOnInput = app.preferences.settings.value.onlyShowWhenInputFocused
        val dimmed = app.overlayController.isBubbleDimmed

        // Zero-IPC standby fast path: skip passive accessibility tree queries whenever
        // the bubble is already visible and awake.
        if (!onlyOnInput && !dimmed) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastPassiveCheckMs < 250L) return
        lastPassiveCheckMs = now

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val hasEditable = TextInjector.hasFocusedEditableFast(this, event.source)
                app.overlayController.notifyAccessibilityContextChanged(hasEditable)
            }
            else -> Unit
        }
    }

    private fun handleWatchedTextChanged(
        event: AccessibilityEvent,
        watch: PostDictationCorrectionWatch
    ) {
        // Never inspect password inputs
        if (event.isPassword) return
        val pkg = event.packageName?.toString()
        if (pkg != watch.targetPackage) return

        val rawFromEvent = event.text?.joinToString("").orEmpty().ifEmpty {
            val src = event.source
            if (src != null) {
                if (src.isPassword) return
                TextInjector.resolveEditableBaseText(
                    existingText = src.text?.toString() ?: "",
                    isShowingHint = src.isShowingHintText,
                    hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        src.hintText?.toString()
                    } else {
                        null
                    },
                    contentDescription = src.contentDescription?.toString(),
                    selectionStart = src.textSelectionStart,
                    selectionEnd = src.textSelectionEnd
                )
            } else {
                ""
            }
        }
        val currentText = TextInjector.resolveEditableBaseText(
            existingText = rawFromEvent,
            isShowingHint = false,
            selectionStart = -1,
            selectionEnd = -1
        )

        // Ignore echo of our own ACTION_SET_TEXT injection
        if (currentText == watch.fullInjectedText) return

        // Field became empty/placeholder (user hit Send): commit last edited state and exit watch immediately!
        if (currentText.isBlank()) {
            stopCorrectionWatchInternal(commitPending = true)
            return
        }

        latestEditedFullText = currentText
        mainHandler.removeCallbacks(quietCommitRunnable)
        mainHandler.postDelayed(quietCommitRunnable, 1_800L)
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        stopCorrectionWatchInternal(commitPending = false)
        if (activeInstance === this) {
            activeInstance = null
        }
        HexApplication.instance.overlayController.syncAttachment()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var activeInstance: HexAccessibilityService? = null
            private set

        /**
         * Isolates the edited dictated segment from the full field text by stripping the
         * unchanged pre-existing prefix and suffix around the insertion anchor.
         */
        fun extractEditedSegment(
            fullEditedText: String,
            prefixBeforeCursor: String,
            suffixAfterCursor: String
        ): String {
            var segment = fullEditedText
            if (prefixBeforeCursor.isNotEmpty() && segment.startsWith(prefixBeforeCursor)) {
                segment = segment.substring(prefixBeforeCursor.length)
            }
            if (suffixAfterCursor.isNotEmpty() && segment.endsWith(suffixAfterCursor)) {
                segment = segment.substring(0, segment.length - suffixAfterCursor.length)
            }
            return segment.trim()
        }
    }
}

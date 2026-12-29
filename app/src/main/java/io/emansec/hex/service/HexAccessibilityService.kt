package io.emansec.hex.service

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import io.emansec.hex.HexApplication

class HexAccessibilityService : AccessibilityService() {

    private var lastPassiveCheckMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        val app = HexApplication.instance
        app.overlayController.syncAttachment()
        app.overlayController.notifyAccessibilityContextChanged(
            TextInjector.hasFocusedEditableFast(this, eventSource = null)
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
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

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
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
    }
}

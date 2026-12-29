package io.emansec.hex

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.emansec.hex.asr.ModelManager
import io.emansec.hex.asr.TinyAsrEngine
import io.emansec.hex.audio.AudioCaptureController
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.DictationVaultRepository
import io.emansec.hex.data.HexPreferences
import io.emansec.hex.data.PersonalLexiconRepository
import io.emansec.hex.service.DictationCoordinator
import io.emansec.hex.service.OverlayBubbleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HexApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var preferences: HexPreferences
        private set
    lateinit var vault: DictationVaultRepository
        private set
    lateinit var lexicon: PersonalLexiconRepository
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var asrEngine: TinyAsrEngine
        private set
    lateinit var audioCapture: AudioCaptureController
        private set
    lateinit var feedback: HexFeedbackEngine
        private set
    lateinit var coordinator: DictationCoordinator
        private set
    lateinit var overlayController: OverlayBubbleController
        private set

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                io.emansec.hex.service.HexAccessibilityService.activeInstance
                    ?.stopCorrectionWatch(commitPending = true)
                asrEngine.hibernateIfIdle()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        preferences = HexPreferences(this)
        vault = DictationVaultRepository(this)
        lexicon = PersonalLexiconRepository(this)
        modelManager = ModelManager(this)
        asrEngine = TinyAsrEngine(modelManager)
        audioCapture = AudioCaptureController(appScope)
        feedback = HexFeedbackEngine(this)
        coordinator = DictationCoordinator(
            appContext = this,
            scope = appScope,
            preferences = preferences,
            vault = vault,
            lexicon = lexicon,
            asrEngine = asrEngine,
            audioCapture = audioCapture,
            feedback = feedback
        )
        overlayController = OverlayBubbleController(
            appContext = this,
            scope = appScope,
            preferences = preferences,
            coordinator = coordinator,
            feedback = feedback
        )

        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        // Extract bundled INT4 models to disk once and park in ultra-low-RAM Standby.
        // Touch-down prewarm wakes the native weights in ~120-180 ms in parallel with mic capture.
        appScope.launch {
            asrEngine.prepareOnDiskForStandby(preferences.settings.value.activePackId)
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::asrEngine.isInitialized) return
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                asrEngine.hibernateIfIdle()
                asrEngine.purgeNativeHeapIfIdle()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                asrEngine.scheduleStandbyHibernation(delayMs = 8_000L)
                asrEngine.purgeNativeHeapIfIdle()
            }
        }
    }

    companion object {
        @Volatile
        lateinit var instance: HexApplication
            private set
    }
}

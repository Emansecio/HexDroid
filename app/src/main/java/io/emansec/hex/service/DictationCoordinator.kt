package io.emansec.hex.service

import android.content.Context
import android.os.SystemClock
import io.emansec.hex.asr.TinyAsrEngine
import io.emansec.hex.audio.AudioCaptureController
import io.emansec.hex.audio.HexFeedbackEngine
import io.emansec.hex.data.DeliveryMode
import io.emansec.hex.data.DictationVaultRepository
import io.emansec.hex.data.HexPreferences
import io.emansec.hex.data.PersonalLexiconRepository
import io.emansec.hex.data.VaultEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface BubbleState {
    data object Idle : BubbleState
    data class Recording(
        val locked: Boolean,
        val cancelArmed: Boolean,
        val lockArmed: Boolean,
        val elapsedSeconds: Int
    ) : BubbleState
    data object Transcribing : BubbleState
    data class Delivered(
        val mode: DeliveryMode,
        val targetLabel: String
    ) : BubbleState
    data class Notice(val label: String, val isError: Boolean = false) : BubbleState
}

class DictationCoordinator(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val preferences: HexPreferences,
    private val vault: DictationVaultRepository,
    private val lexicon: PersonalLexiconRepository,
    private val asrEngine: TinyAsrEngine,
    private val audioCapture: AudioCaptureController,
    private val feedback: HexFeedbackEngine
) {

    private val _bubbleState = MutableStateFlow<BubbleState>(BubbleState.Idle)
    val bubbleState: StateFlow<BubbleState> = _bubbleState.asStateFlow()

    val waveformBars: StateFlow<FloatArray> = audioCapture.waveformBars
    val livePreviewText: StateFlow<String> = asrEngine.livePreviewText
    val micMutedWarning: StateFlow<Boolean> = audioCapture.micMutedWarning

    private var timerJob: Job? = null
    private var settleJob: Job? = null
    private var sessionInitJob: Job? = null
    private var liveInjectionJob: Job? = null
    private var activeLiveSession: LiveInsertionSession? = null
    private var activeFieldContext: String = ""
    private var activeCaptureToken: Long = 0L
    private var recordStartElapsedMs: Long = 0L

    fun formatLivePreview(raw: String): String =
        lexicon.applyPreferredSpelling(raw, surroundingContext = activeFieldContext)

    /** Starts waking a hibernated native model in parallel while the user holds the orb. */
    fun prewarmForTouchDown() {
        val settings = preferences.settings.value
        asrEngine.prewarmAsync(settings.activePackId, settings.languageMode)
    }

    fun startDictation(lockedInitial: Boolean) {
        val current = _bubbleState.value
        if (current is BubbleState.Recording || current is BubbleState.Transcribing) return

        val snap = PermissionHelper.inspect(appContext)
        if (!snap.microphoneGranted) {
            showTransientNotice("Permita o microfone no app Hex", isError = true, holdMs = 1500L)
            return
        }

        // If foreground mic service isn't running yet, transparently prime it
        if (!HexVoiceService.isRunning) {
            MicPrimeActivity.launchToPrime(appContext)
        }

        // Flush any pending post-dictation correction edit from the previous message BEFORE opening
        // the next TinyASR session so the learned fix immediately biases the new dictation.
        HexAccessibilityService.activeInstance?.stopCorrectionWatch(commitPending = true)

        settleJob?.cancel()
        sessionInitJob?.cancel()
        liveInjectionJob?.cancel()
        val settings = preferences.settings.value
        val token = asrEngine.allocateCaptureToken()
        activeCaptureToken = token

        // Snapshot currently focused chat/text field so words stream live into it as the user speaks
        // and existing words around the cursor bias TinyASR's native BPE decoder.
        val liveSession = TextInjector.beginLiveInsertionSession()
        activeLiveSession = liveSession
        val fieldContextText = buildFieldContext(liveSession)
        activeFieldContext = fieldContextText
        val targetPackage = liveSession?.targetPackage

        // Transition immediately to Recording so the 120 Hz spring morph and AudioRecord start at t=0
        recordStartElapsedMs = SystemClock.elapsedRealtime()
        _bubbleState.value = BubbleState.Recording(
            locked = lockedInitial,
            cancelArmed = false,
            lockArmed = false,
            elapsedSeconds = 0
        )
        feedback.onRecordingStart(settings.hapticStrength, settings.soundCues)
        startElapsedTicker()
        startLiveFieldStreaming(token, liveSession, settings.liveStreamingPreview)

        audioCapture.startCapture(
            onPcmChunk = { chunk, len ->
                asrEngine.enqueuePcmChunk(token, chunk, len)
            },
            onStartError = { errMsg ->
                if (activeCaptureToken != token) return@startCapture
                timerJob?.cancel()
                sessionInitJob?.cancel()
                liveInjectionJob?.cancel()
                activeLiveSession?.let { TextInjector.revertLiveInsertion(it) }
                activeLiveSession = null
                asrEngine.cancelCaptureSession(token)
                feedback.onCancelledOrError(settings.hapticStrength, settings.soundCues)
                // Trigger MicPrimeActivity so next press has foreground mic token
                MicPrimeActivity.launchToPrime(appContext)
                showTransientNotice(errMsg, isError = true, holdMs = 1800L)
            }
        )

        // Open (or wake from standby in ~220-370 ms) the native ASR session in parallel with mic capture
        sessionInitJob = scope.launch {
            val vocabContext = lexicon.buildContextPayload(
                includeAutoLearned = settings.autoLearnVocabulary,
                fieldContextText = fieldContextText,
                targetPackage = targetPackage
            )
            val sessionOk = asrEngine.openNativeSession(
                token = token,
                packId = settings.activePackId,
                languageMode = settings.languageMode,
                vocabContext = vocabContext
            )
            if (!sessionOk && activeCaptureToken == token && _bubbleState.value is BubbleState.Recording) {
                timerJob?.cancel()
                liveInjectionJob?.cancel()
                audioCapture.stopCapture()
                activeLiveSession?.let { TextInjector.revertLiveInsertion(it) }
                activeLiveSession = null
                asrEngine.cancelCaptureSession(token)
                feedback.onCancelledOrError(settings.hapticStrength, settings.soundCues)
                showTransientNotice("Falha ao abrir sessão de voz", isError = true, holdMs = 1500L)
            }
        }
    }

    fun updatePttGestureAffordance(cancelArmed: Boolean, lockArmed: Boolean) {
        val current = _bubbleState.value as? BubbleState.Recording ?: return
        if (current.locked) return
        val settings = preferences.settings.value

        if (cancelArmed && !current.cancelArmed) {
            feedback.onCancelThresholdCrossed(settings.hapticStrength)
        }
        if (lockArmed && !current.lockArmed) {
            feedback.onLockEngaged(settings.hapticStrength)
        }

        _bubbleState.value = current.copy(
            cancelArmed = cancelArmed,
            lockArmed = lockArmed
        )
    }

    fun lockActiveRecording() {
        val current = _bubbleState.value as? BubbleState.Recording ?: return
        if (current.locked) return
        feedback.onLockEngaged(preferences.settings.value.hapticStrength)
        _bubbleState.value = current.copy(
            locked = true,
            cancelArmed = false,
            lockArmed = false
        )
    }

    fun cancelActiveRecording() {
        val current = _bubbleState.value
        if (current !is BubbleState.Recording && current !is BubbleState.Transcribing) return
        val token = activeCaptureToken
        timerJob?.cancel()
        sessionInitJob?.cancel()
        liveInjectionJob?.cancel()
        audioCapture.stopCapture()
        val session = activeLiveSession
        activeLiveSession = null
        if (session != null) {
            TextInjector.revertLiveInsertion(session)
        }
        val settings = preferences.settings.value
        feedback.onCancelledOrError(settings.hapticStrength, settings.soundCues)
        asrEngine.cancelCaptureSession(token)
        showTransientNotice("Cancelado", isError = false, holdMs = 650L)
    }

    fun finishAndDeliver() {
        val current = _bubbleState.value as? BubbleState.Recording ?: return
        val token = activeCaptureToken
        val heldMs = SystemClock.elapsedRealtime() - recordStartElapsedMs
        timerJob?.cancel()
        liveInjectionJob?.cancel()
        audioCapture.stopCapture()

        val liveSession = activeLiveSession
        activeLiveSession = null

        val settings = preferences.settings.value
        if (heldMs < 340L && !current.locked) {
            sessionInitJob?.cancel()
            if (liveSession != null) {
                TextInjector.revertLiveInsertion(liveSession)
            }
            asrEngine.cancelCaptureSession(token)
            showTransientNotice("Segure para falar", isError = false, holdMs = 900L)
            return
        }

        _bubbleState.value = BubbleState.Transcribing
        scope.launch {
            // Wait if wake-from-standby session init is still completing its final milliseconds
            sessionInitJob?.join()
            if (activeCaptureToken != token) return@launch
            val outcome = asrEngine.finishCaptureSession(
                token = token,
                fillerCleanup = settings.fillerCleanup
            )
            val cleanText = lexicon.applyPreferredSpelling(
                text = outcome.text.trim(),
                surroundingContext = activeFieldContext
            )
            if (cleanText.isEmpty()) {
                if (liveSession != null) {
                    TextInjector.revertLiveInsertion(liveSession)
                }
                feedback.onCancelledOrError(settings.hapticStrength, playSound = false)
                showTransientNotice("Sem fala", isError = false, holdMs = 800L)
                return@launch
            }

            val preservedProper = lexicon.preservedProperWords()
            val injection = TextInjector.finalizeLiveInsertion(
                context = appContext,
                session = liveSession,
                transcript = cleanText,
                alwaysCopyClipboard = settings.alwaysCopyClipboard,
                preservedProperWords = preservedProper
            )

            val formattedForVault = TextInjector.formatDictatedTextForContext(
                dictatedText = cleanText,
                context = CapitalizationContext.SENTENCE_START,
                preservedProperWords = preservedProper
            )
            if (settings.autoLearnVocabulary) {
                lexicon.learnFromTranscriptAsync(
                    transcript = formattedForVault,
                    targetPackage = injection.targetPackage
                )
                // Watch the injected field briefly (max 20 s, 0 standby IPC) to automatically learn
                // any manual typo correction the user makes before sending.
                val targetPkg = injection.targetPackage
                if (injection.mode == DeliveryMode.INJECTED_TO_CHAT &&
                    !targetPkg.isNullOrBlank() &&
                    injection.fullFieldText.isNotBlank() &&
                    injection.injectedText.isNotBlank()
                ) {
                    HexAccessibilityService.activeInstance?.beginCorrectionWatch(
                        PostDictationCorrectionWatch(
                            targetPackage = targetPkg,
                            prefixBeforeCursor = injection.prefixBeforeCursor,
                            suffixAfterCursor = injection.suffixAfterCursor,
                            injectedText = injection.injectedText,
                            fullInjectedText = injection.fullFieldText,
                            onCommitEditedSegment = { editedSegment ->
                                lexicon.learnFromFieldEdit(
                                    dictatedText = injection.injectedText,
                                    editedText = editedSegment,
                                    fieldPrefixBefore = injection.prefixBeforeCursor
                                )
                            }
                        )
                    )
                }
            }
            vault.record(
                VaultEntry(
                    text = formattedForVault,
                    timestampMs = System.currentTimeMillis(),
                    language = outcome.detectedLanguage,
                    durationSec = outcome.audioDurationSec,
                    rtf = outcome.rtf,
                    deliveryMode = injection.mode,
                    targetAppLabel = injection.targetAppLabel
                )
            )

            if (injection.mode == DeliveryMode.INJECTED_TO_CHAT) {
                feedback.onInjectedToChat(settings.hapticStrength, settings.soundCues)
            } else {
                feedback.onSavedToClipboard(settings.hapticStrength, settings.soundCues)
            }

            _bubbleState.value = BubbleState.Delivered(
                mode = injection.mode,
                targetLabel = injection.targetAppLabel
            )

            val holdDuration = if (injection.mode == DeliveryMode.INJECTED_TO_CHAT) 540L else 850L
            settleJob?.cancel()
            settleJob = scope.launch {
                delay(holdDuration)
                if (_bubbleState.value is BubbleState.Delivered) {
                    _bubbleState.value = BubbleState.Idle
                }
            }
        }
    }

    private fun startLiveFieldStreaming(
        token: Long,
        session: LiveInsertionSession?,
        liveStreamingEnabled: Boolean
    ) {
        liveInjectionJob?.cancel()
        if (session == null || !liveStreamingEnabled) return
        liveInjectionJob = scope.launch {
            var lastInjectMs = 0L
            asrEngine.livePreviewText.collect { preview ->
                if (activeCaptureToken != token) return@collect
                if (_bubbleState.value !is BubbleState.Recording) return@collect
                if (preview.isBlank()) return@collect

                val now = SystemClock.elapsedRealtime()
                val waitMs = 110L - (now - lastInjectMs)
                if (waitMs > 0L) {
                    delay(waitMs)
                }
                if (activeCaptureToken != token || _bubbleState.value !is BubbleState.Recording) {
                    return@collect
                }
                val latest = asrEngine.livePreviewText.value
                if (latest.isNotBlank()) {
                    val normalizedLive = lexicon.applyPreferredSpelling(
                        text = latest,
                        surroundingContext = activeFieldContext
                    )
                    TextInjector.updateLiveInsertion(
                        session = session,
                        liveTranscript = normalizedLive,
                        isFinal = false,
                        preservedProperWords = lexicon.preservedProperWords()
                    )
                    lastInjectMs = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private fun startElapsedTicker() {
        timerJob?.cancel()
        timerJob = scope.launch {
            var nextSec = 1
            while (isActive) {
                val targetMs = recordStartElapsedMs + nextSec * 1000L
                val waitMs = (targetMs - SystemClock.elapsedRealtime()).coerceAtLeast(50L)
                delay(waitMs)
                val rec = _bubbleState.value as? BubbleState.Recording ?: break
                val actualSec = ((SystemClock.elapsedRealtime() - recordStartElapsedMs) / 1000L)
                    .toInt()
                    .coerceAtLeast(nextSec)
                if (actualSec != rec.elapsedSeconds) {
                    _bubbleState.value = rec.copy(elapsedSeconds = actualSec)
                }
                nextSec = actualSec + 1
            }
        }
    }

    private fun buildFieldContext(session: LiveInsertionSession?): String {
        if (session == null) return ""
        val prefix = session.prefixBeforeCursor.takeLast(200).trim()
        val suffix = session.suffixAfterCursor.take(60).trim()
        return when {
            prefix.isNotEmpty() && suffix.isNotEmpty() -> "$prefix $suffix"
            prefix.isNotEmpty() -> prefix
            else -> suffix
        }
    }

    private fun showTransientNotice(label: String, isError: Boolean, holdMs: Long) {
        settleJob?.cancel()
        _bubbleState.value = BubbleState.Notice(label = label, isError = isError)
        settleJob = scope.launch {
            delay(holdMs)
            if (_bubbleState.value is BubbleState.Notice) {
                _bubbleState.value = BubbleState.Idle
            }
        }
    }
}

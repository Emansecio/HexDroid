package io.emansec.hex.asr

import android.os.SystemClock
import io.emansec.hex.data.VocabContextPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

data class DictationOutcome(
    val text: String,
    val detectedLanguage: String,
    val audioDurationSec: Float,
    val processingMs: Long,
    val rtf: Float
)

/**
 * Thread-safe bounded PCM chunk queue so AudioRecord never blocks while a hibernated
 * native model wakes from disk (~120-180 ms) on the big-core native thread.
 */
internal class SessionPcmQueue(private val maxBufferedChunks: Int = 200) {
    private data class QueuedChunk(val token: Long, val pcm: FloatArray, val count: Int)
    private val lock = Any()
    private var queue = ArrayDeque<QueuedChunk>(16)

    fun enqueue(token: Long, pcm: FloatArray, count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            if (queue.size >= maxBufferedChunks) {
                queue.removeFirst()
            }
            queue.addLast(QueuedChunk(token, pcm, count))
        }
    }

    fun drainForToken(token: Long, consumer: (FloatArray, Int) -> Unit): Int {
        var processed = 0
        while (true) {
            val next = synchronized(lock) {
                while (queue.isNotEmpty() && queue.first().token != token) {
                    queue.removeFirst()
                }
                if (queue.isEmpty()) null else queue.removeFirst()
            } ?: break
            consumer(next.pcm, next.count)
            processed++
        }
        return processed
    }

    fun clear() {
        synchronized(lock) {
            // Reallocate tiny deque so peak dictation capacity does not stay retained in standby
            queue = ArrayDeque(16)
        }
    }
}

class TinyAsrEngine(
    private val modelManager: ModelManager,
    private val defaultStandbyIdleMs: Long = 30_000L
) {

    // Single pinned native worker thread so Linux CPU affinity stays bound to ARM64 big/prime cores
    private val nativeDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hex-tinyasr-bigcore").apply {
            priority = Thread.MAX_PRIORITY
        }
    }.asCoroutineDispatcher()

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _engineState = MutableStateFlow<ModelEngineState>(ModelEngineState.Idle)
    val engineState: StateFlow<ModelEngineState> = _engineState.asStateFlow()

    private val _livePreviewText = MutableStateFlow("")
    val livePreviewText: StateFlow<String> = _livePreviewText.asStateFlow()

    // Native context state (mutated exclusively on nativeDispatcher; @Volatile for fast-path reads)
    @Volatile private var ctxHandle: Long = 0L
    @Volatile private var loadedPackId: String? = null
    @Volatile private var loadedWithLid: Boolean = false
    private var loadedFiles: ModelManager.ResolvedModelFiles? = null
    private var supportedLangs: List<String> = emptyList()

    // Active push-to-talk session state (accessed exclusively on nativeDispatcher)
    private var activeSessionHandle: Long = 0L
    private var activeSessionLang: String = "pt"
    private var activeContextPayload: VocabContextPayload = VocabContextPayload()
    private var awaitingAutoLid: Boolean = false
    private var autoLidCandidates: String = "pt,en"
    private var lidPreBuffer = FloatArray(0)
    private var lidPreBufferLen = 0
    private var lidActiveSpeechSamples = 0
    private var totalPushedSamples = 0L
    private var activeInferenceNs = 0L
    private var nativeSessionToken: Long = 0L
    private val accumulator = TinyAsrTranscriptAccumulator()

    // Lock-free / synchronized coordination between IO AudioRecord and nativeDispatcher
    private val activeToken = AtomicLong(0L)
    private val capturingActive = AtomicBoolean(false)
    private val drainScheduled = AtomicBoolean(false)
    private val pcmQueue = SessionPcmQueue()
    private val standbyTimerRef = AtomicReference<Job?>(null)

    /**
     * Ensures bundled model files exist on disk without holding ~90 MB of weights in RAM
     * when the process starts in standby. Transitions cleanly to [ModelEngineState.Standby].
     */
    suspend fun prepareOnDiskForStandby(packId: String): Boolean {
        if (!TinyAsrNative.ensureLoaded()) {
            _engineState.value = ModelEngineState.Error("Biblioteca nativa libtinyasr_jni.so indisponível")
            return false
        }
        val existing = modelManager.peekReadyDiskFiles(packId)
        if (existing != null) {
            if (_engineState.value is ModelEngineState.Idle) {
                _engineState.value = ModelEngineState.Standby(existing.pack)
            }
            return true
        }
        return try {
            val resolved = modelManager.ensureCoreAndPackReady(packId) { msg, progress ->
                _engineState.value = ModelEngineState.Preparing(msg, progress)
            }
            if (_engineState.value !is ModelEngineState.Ready) {
                _engineState.value = ModelEngineState.Standby(resolved.pack)
            }
            true
        } catch (t: Throwable) {
            _engineState.value = ModelEngineState.Error(t.message ?: "Erro ao preparar arquivos do motor ASR")
            false
        }
    }

    /**
     * Non-blocking touch-down prewarm: starts waking the native weights in parallel while the user
     * holds the orb (185 ms), eliminating cold-load latency without keeping RAM pinned 24/7.
     */
    fun prewarmAsync(packId: String, languageMode: String, graceStandbyMs: Long = 25_000L) {
        engineScope.launch {
            val ok = loadPack(packId, requireLid = needsLidForMode(languageMode))
            if (ok && !capturingActive.get()) {
                scheduleStandbyHibernation(graceStandbyMs)
            }
        }
    }

    suspend fun loadPack(packId: String, requireLid: Boolean = true): Boolean {
        if (!TinyAsrNative.ensureLoaded()) {
            _engineState.value = ModelEngineState.Error("Biblioteca nativa libtinyasr_jni.so indisponível")
            return false
        }

        val currentState = _engineState.value
        if (ctxHandle != 0L && loadedPackId == packId && currentState is ModelEngineState.Ready) {
            if (!requireLid || loadedWithLid) {
                return true
            }
        }

        return try {
            val resolved = modelManager.peekReadyDiskFiles(packId)
                ?: modelManager.ensureCoreAndPackReady(packId) { msg, progress ->
                    _engineState.value = ModelEngineState.Preparing(msg, progress)
                }

            withContext(nativeDispatcher) {
                ensureContextOnNative(resolved, requireLid)
            }
        } catch (t: Throwable) {
            _engineState.value = ModelEngineState.Error(t.message ?: "Erro ao preparar motor ASR")
            false
        }
    }

    /**
     * Allocates a new capture token synchronously so AudioRecord can start streaming PCM
     * into [enqueuePcmChunk] immediately while [openNativeSession] wakes any hibernated model.
     */
    fun allocateCaptureToken(): Long {
        standbyTimerRef.getAndSet(null)?.cancel()
        capturingActive.set(true)
        val token = activeToken.incrementAndGet()
        pcmQueue.clear()
        _livePreviewText.value = ""
        return token
    }

    suspend fun openNativeSession(
        token: Long,
        packId: String,
        languageMode: String,
        vocabContext: VocabContextPayload = VocabContextPayload()
    ): Boolean {
        if (activeToken.get() != token) return false
        if (!TinyAsrNative.ensureLoaded()) {
            _engineState.value = ModelEngineState.Error("Biblioteca nativa libtinyasr_jni.so indisponível")
            return false
        }

        val needsLid = needsLidForMode(languageMode)
        val resolved = try {
            modelManager.peekReadyDiskFiles(packId)
                ?: modelManager.ensureCoreAndPackReady(packId) { msg, progress ->
                    _engineState.value = ModelEngineState.Preparing(msg, progress)
                }
        } catch (t: Throwable) {
            _engineState.value = ModelEngineState.Error(t.message ?: "Erro ao preparar motor ASR")
            return false
        }

        return withContext(nativeDispatcher) {
            if (activeToken.get() != token) return@withContext false
            if (!ensureContextOnNative(resolved, needsLid)) return@withContext false
            if (activeToken.get() != token) return@withContext false

            closeActiveSessionInternal()
            accumulator.reset()
            _livePreviewText.value = ""
            totalPushedSamples = 0L
            activeInferenceNs = 0L
            lidPreBufferLen = 0
            lidActiveSpeechSamples = 0
            activeContextPayload = vocabContext

            val pack = modelManager.findPack(loadedPackId ?: packId)
            val normalizedMode = languageMode.trim()

            val ok = if (needsLid) {
                awaitingAutoLid = true
                autoLidCandidates = pack.defaultCandidates
                activeSessionLang = supportedLangs.firstOrNull { it == "pt" }
                    ?: supportedLangs.firstOrNull()
                    ?: "en"
                true
            } else {
                awaitingAutoLid = false
                val targetLang = resolveSupportedLanguage(normalizedMode)
                activeSessionLang = targetLang
                activeSessionHandle = TinyAsrNative.nativeSessionNew(
                    handle = ctxHandle,
                    lang = targetLang,
                    beam = 4,
                    lowCpu = false
                )
                if (activeSessionHandle != 0L) {
                    applyActiveContextToSession()
                }
                activeSessionHandle != 0L
            }

            if (ok) {
                nativeSessionToken = token
                drainPendingPcmOnNative(token)
            }
            ok
        }
    }

    /** Non-blocking enqueue called by AudioRecord IO loop; never stalls audio capture. */
    fun enqueuePcmChunk(token: Long, chunk: FloatArray, count: Int) {
        if (activeToken.get() != token || count <= 0) return
        pcmQueue.enqueue(token, chunk, count)
        if (drainScheduled.compareAndSet(false, true)) {
            engineScope.launch(nativeDispatcher) {
                try {
                    if (nativeSessionToken == token && activeToken.get() == token) {
                        drainPendingPcmOnNative(token)
                    }
                } finally {
                    drainScheduled.set(false)
                    // Catch any chunk enqueued between loop exit and flag reset
                    if (nativeSessionToken == token && activeToken.get() == token) {
                        drainPendingPcmOnNative(token)
                    }
                }
            }
        }
    }

    suspend fun finishCaptureSession(token: Long, fillerCleanup: Boolean): DictationOutcome = withContext(nativeDispatcher) {
        val finishStartMs = SystemClock.elapsedRealtime()

        if (nativeSessionToken == token) {
            drainPendingPcmOnNative(token)
        }

        if (awaitingAutoLid && lidPreBufferLen > 0) {
            promoteAutoLidBufferToSession()
        }

        if (activeSessionHandle != 0L) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val finalEvents = TinyAsrNative.nativeSessionFinish(activeSessionHandle)
            activeInferenceNs += (SystemClock.elapsedRealtimeNanos() - t0)
            accumulator.applyEventsJson(finalEvents)
        }

        val rawText = accumulator.buildFinalText(cleanTrailingCutoff = true)
        val finalText = if (fillerCleanup) applyLightPolish(rawText) else rawText
        val detectedLang = activeSessionLang.uppercase()
        val durationSec = (totalPushedSamples.toFloat() / 16_000f).coerceAtLeast(0.1f)
        val totalProcMs = ((activeInferenceNs / 1_000_000L).coerceAtLeast(1L)).let {
            maxOf(it, SystemClock.elapsedRealtime() - finishStartMs)
        }
        val rtf = ((totalProcMs / 1000f) / durationSec).coerceAtLeast(0.005f)

        closeActiveSessionInternal()
        nativeSessionToken = 0L
        pcmQueue.clear()
        capturingActive.set(false)
        _livePreviewText.value = ""
        scheduleStandbyHibernation(defaultStandbyIdleMs)

        DictationOutcome(
            text = finalText,
            detectedLanguage = detectedLang,
            audioDurationSec = durationSec,
            processingMs = totalProcMs,
            rtf = rtf
        )
    }

    fun cancelCaptureSession(token: Long) {
        activeToken.compareAndSet(token, token + 1L)
        capturingActive.set(false)
        pcmQueue.clear()
        _livePreviewText.value = ""
        engineScope.launch(nativeDispatcher) {
            closeActiveSessionInternal()
            nativeSessionToken = 0L
            accumulator.reset()
            lidPreBufferLen = 0
            totalPushedSamples = 0L
            if (ctxHandle != 0L) {
                scheduleStandbyHibernation(defaultStandbyIdleMs)
            }
        }
    }

    /**
     * Releases native TinyASR/TinyLID weights and purges Scudo heap pages back to Linux when idle.
     * Safe to invoke from screen-off, onTrimMemory, or idle timer; no-ops while dictating.
     */
    fun hibernateIfIdle() {
        standbyTimerRef.getAndSet(null)?.cancel()
        if (capturingActive.get()) return
        engineScope.launch(nativeDispatcher) {
            if (capturingActive.get() || activeSessionHandle != 0L || awaitingAutoLid) {
                return@launch
            }
            if (ctxHandle != 0L) {
                val packId = loadedPackId ?: "en-es-it-pt"
                TinyAsrNative.nativeRelease(ctxHandle)
                ctxHandle = 0L
                loadedWithLid = false
                loadedFiles = null
                lidPreBuffer = FloatArray(0)
                lidPreBufferLen = 0
                accumulator.reset()
                _engineState.value = ModelEngineState.Standby(modelManager.findPack(packId))
            }
        }
    }

    fun scheduleStandbyHibernation(delayMs: Long = defaultStandbyIdleMs) {
        standbyTimerRef.getAndSet(null)?.cancel()
        if (delayMs <= 0L) return
        val nextJob = engineScope.launch {
            delay(delayMs)
            hibernateIfIdle()
        }
        standbyTimerRef.getAndSet(nextJob)?.cancel()
    }

    /** Purges freed Scudo native pages back to Linux when the engine is not actively capturing. */
    fun purgeNativeHeapIfIdle() {
        if (capturingActive.get()) return
        if (!TinyAsrNative.ensureLoaded()) return
        engineScope.launch(nativeDispatcher) {
            if (!capturingActive.get() && activeSessionHandle == 0L) {
                TinyAsrNative.nativePurgeHeap()
            }
        }
    }

    private fun needsLidForMode(languageMode: String): Boolean =
        languageMode.trim().equals("AUTO", ignoreCase = true)

    private fun ensureContextOnNative(
        resolved: ModelManager.ResolvedModelFiles,
        requireLid: Boolean
    ): Boolean {
        if (ctxHandle != 0L && loadedPackId == resolved.pack.id) {
            if (requireLid && !loadedWithLid && resolved.lidFile != null) {
                val loaded = TinyAsrNative.nativeLoadLid(
                    handle = ctxHandle,
                    lidPath = resolved.lidFile.absolutePath,
                    vadPath = resolved.vadFile.absolutePath
                )
                loadedWithLid = loaded
                _engineState.value = ModelEngineState.Ready(
                    pack = resolved.pack,
                    supportedLanguages = supportedLangs,
                    hasLid = loadedWithLid,
                    hasParagrapher = resolved.paraFile != null
                )
            }
            return true
        }

        closeActiveSessionInternal()
        if (ctxHandle != 0L) {
            TinyAsrNative.nativeRelease(ctxHandle)
            ctxHandle = 0L
            loadedWithLid = false
        }

        val lidPathArg = if (requireLid) resolved.lidFile?.absolutePath else null
        val handle = TinyAsrNative.nativeInit(
            asrPath = resolved.asrFile.absolutePath,
            vadPath = resolved.vadFile.absolutePath,
            paraPath = resolved.paraFile?.absolutePath,
            lidPath = lidPathArg
        )

        if (handle == 0L) {
            _engineState.value = ModelEngineState.Error("Falha ao inicializar modelo ${resolved.pack.id}")
            return false
        }

        ctxHandle = handle
        loadedPackId = resolved.pack.id
        loadedFiles = resolved
        loadedWithLid = lidPathArg != null
        val langsCsv = TinyAsrNative.nativeSupportedLanguages(handle)
        supportedLangs = langsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        _engineState.value = ModelEngineState.Ready(
            pack = resolved.pack,
            supportedLanguages = supportedLangs,
            hasLid = loadedWithLid,
            hasParagrapher = resolved.paraFile != null
        )
        return true
    }

    private fun drainPendingPcmOnNative(token: Long) {
        pcmQueue.drainForToken(token) { chunk, count ->
            processPcmChunkOnNative(chunk, count)
        }
    }

    private fun processPcmChunkOnNative(chunk: FloatArray, count: Int) {
        if (ctxHandle == 0L || count <= 0) return
        totalPushedSamples += count

        if (awaitingAutoLid) {
            appendToPreBuffer(chunk, count)
            if (chunkHasSpeechEnergy(chunk, count)) {
                lidActiveSpeechSamples += count
            }
            // Promote as soon as ~0.48 s of active speech (>= 0.64 s total) is heard, or at 1.0 s max,
            // so live streaming starts nearly twice as fast in AUTO mode without hurting LID accuracy.
            val enoughActiveSpeech = lidActiveSpeechSamples >= 7_680 && lidPreBufferLen >= 10_240
            if (enoughActiveSpeech || lidPreBufferLen >= 16_000) {
                promoteAutoLidBufferToSession()
            }
            return
        }

        if (activeSessionHandle != 0L) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val eventsJson = TinyAsrNative.nativeSessionPush(activeSessionHandle, chunk, count)
            activeInferenceNs += (SystemClock.elapsedRealtimeNanos() - t0)
            if (accumulator.applyEventsJson(eventsJson)) {
                _livePreviewText.value = accumulator.buildLivePreview()
            }
        }
    }

    private fun promoteAutoLidBufferToSession() {
        awaitingAutoLid = false
        val t0 = SystemClock.elapsedRealtimeNanos()
        val detected = TinyAsrNative.nativeDetectLanguage(
            handle = ctxHandle,
            pcm = lidPreBuffer,
            length = lidPreBufferLen,
            candidates = autoLidCandidates
        )
        // One-shot TinyLID release: frees ~25-31 MB immediately once the language is locked in.
        // Next AUTO dictation reloads TinyLID (~30 ms) overlapped with the first 0.64 s of capture.
        if (loadedWithLid && ctxHandle != 0L) {
            TinyAsrNative.nativeReleaseLid(ctxHandle)
            loadedWithLid = false
        }
        var chosenLang = resolveSupportedLanguage("pt")
        if (detected.contains(':')) {
            val parts = detected.split(':')
            val code = parts[0].trim()
            val prob = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
            if (code.isNotEmpty() && prob >= 0.42f) {
                chosenLang = resolveSupportedLanguage(code)
            }
        }
        activeSessionLang = chosenLang
        activeSessionHandle = TinyAsrNative.nativeSessionNew(
            handle = ctxHandle,
            lang = chosenLang,
            beam = 4,
            lowCpu = false
        )
        if (activeSessionHandle != 0L) {
            applyActiveContextToSession()
        }
        if (activeSessionHandle != 0L && lidPreBufferLen > 0) {
            val evJson = TinyAsrNative.nativeSessionPush(activeSessionHandle, lidPreBuffer, lidPreBufferLen)
            if (accumulator.applyEventsJson(evJson)) {
                _livePreviewText.value = accumulator.buildLivePreview()
            }
        }
        activeInferenceNs += (SystemClock.elapsedRealtimeNanos() - t0)
        lidPreBufferLen = 0
        lidActiveSpeechSamples = 0
        // Drop pre-buffer once streaming starts so idle memory stays tight
        lidPreBuffer = FloatArray(0)
    }

    private fun applyActiveContextToSession() {
        val handle = activeSessionHandle
        val ctx = activeContextPayload
        if (handle == 0L || ctx.isEmpty) return
        TinyAsrNative.nativeSessionSetContext(
            sessionHandle = handle,
            title = ctx.title.ifBlank { null },
            description = ctx.description.ifBlank { null },
            caption = ctx.caption.ifBlank { null },
            score = 1.3f
        )
    }

    private fun chunkHasSpeechEnergy(pcm: FloatArray, count: Int): Boolean {
        if (count <= 0) return false
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = pcm[i]
            sumSq += (s * s).toDouble()
        }
        val rms = sqrt(sumSq / count).toFloat()
        return rms >= 0.008f
    }

    private fun appendToPreBuffer(chunk: FloatArray, count: Int) {
        val needed = lidPreBufferLen + count
        if (needed > lidPreBuffer.size) {
            val initialSize = maxOf(16_000 * 2, needed)
            lidPreBuffer = if (lidPreBuffer.isEmpty()) {
                FloatArray(initialSize)
            } else {
                lidPreBuffer.copyOf(maxOf(needed, lidPreBuffer.size * 2))
            }
        }
        System.arraycopy(chunk, 0, lidPreBuffer, lidPreBufferLen, count)
        lidPreBufferLen += count
    }

    private fun resolveSupportedLanguage(requested: String): String {
        if (supportedLangs.isEmpty()) return requested.lowercase()
        val exact = supportedLangs.firstOrNull { it.equals(requested, ignoreCase = true) }
        if (exact != null) return exact
        val prefix = requested.substringBefore('-').lowercase()
        return supportedLangs.firstOrNull { it.lowercase().startsWith(prefix) }
            ?: supportedLangs.first()
    }

    private fun applyLightPolish(input: String): String {
        if (input.isBlank()) return ""
        return input
            .replace(Regex("\\b(é+|hum+|ahn+|uhm+|eh+)\\b[, ]*", RegexOption.IGNORE_CASE), "")
            .replace(Regex(" {2,}"), " ")
            .trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun closeActiveSessionInternal() {
        if (activeSessionHandle != 0L) {
            TinyAsrNative.nativeSessionFree(activeSessionHandle)
            activeSessionHandle = 0L
        }
        if (loadedWithLid && ctxHandle != 0L) {
            TinyAsrNative.nativeReleaseLid(ctxHandle)
            loadedWithLid = false
        }
        awaitingAutoLid = false
        lidPreBuffer = FloatArray(0)
        lidPreBufferLen = 0
        lidActiveSpeechSamples = 0
    }
}

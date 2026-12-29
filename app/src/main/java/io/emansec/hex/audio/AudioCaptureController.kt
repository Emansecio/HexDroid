package io.emansec.hex.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

class AudioCaptureController(private val scope: CoroutineScope) {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BAR_COUNT = 11
        private val BAR_WEIGHTS = floatArrayOf(
            0.42f, 0.60f, 0.78f, 0.92f, 1.0f, 1.06f, 1.0f, 0.92f, 0.78f, 0.60f, 0.42f
        )
    }

    private val _waveformBars = MutableStateFlow(FloatArray(BAR_COUNT) { 0.08f })
    val waveformBars: StateFlow<FloatArray> = _waveformBars.asStateFlow()

    private val _micMutedWarning = MutableStateFlow(false)
    val micMutedWarning: StateFlow<Boolean> = _micMutedWarning.asStateFlow()

    private val recordLock = Any()
    private val captureGen = AtomicLong(0L)
    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null

    /**
     * Offloads AudioRecord creation and startRecording() onto Dispatchers.IO so the main thread
     * never drops frames during the 120 Hz orb-to-pill spring morph.
     */
    @SuppressLint("MissingPermission")
    fun startCapture(
        onPcmChunk: (FloatArray, Int) -> Unit,
        onStartError: (String) -> Unit
    ) {
        stopCapture()
        val myGen = captureGen.incrementAndGet()
        _micMutedWarning.value = false

        captureJob = scope.launch(Dispatchers.IO) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBufBytes <= 0) {
                if (captureGen.get() == myGen) {
                    withContext(Dispatchers.Main.immediate) {
                        onStartError("Hardware de áudio incompatível com captura 16 kHz")
                    }
                }
                return@launch
            }
            val bufferSizeBytes = maxOf(minBufBytes * 2, SAMPLE_RATE * 4)

            val record = createBestAudioRecord(bufferSizeBytes)
            if (captureGen.get() != myGen || !isActive) {
                runCatching { record?.release() }
                return@launch
            }
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record?.release() }
                withContext(Dispatchers.Main.immediate) {
                    onStartError("Microfone bloqueado pelo Android. Abra o Hex uma vez para liberar o serviço de voz.")
                }
                return@launch
            }

            try {
                record.startRecording()
            } catch (t: Throwable) {
                runCatching { record.release() }
                if (captureGen.get() == myGen) {
                    withContext(Dispatchers.Main.immediate) {
                        onStartError("Não foi possível iniciar o microfone (${t.javaClass.simpleName})")
                    }
                }
                return@launch
            }

            if (captureGen.get() != myGen || !isActive) {
                runCatching { record.stop() }
                runCatching { record.release() }
                return@launch
            }

            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.release() }
                withContext(Dispatchers.Main.immediate) {
                    onStartError("Acesso ao microfone em segundo plano bloqueado. Toque no Hex para ativar.")
                }
                return@launch
            }

            synchronized(recordLock) {
                if (captureGen.get() != myGen) {
                    runCatching { record.stop() }
                    runCatching { record.release() }
                    return@launch
                }
                audioRecord = record
            }

            // 1,280 samples = 80 ms chunks at 16 kHz (exact 2x TinyASR 40 ms internal frames)
            val readBuf = FloatArray(1_280)
            val smoothed = FloatArray(BAR_COUNT) { 0.08f }
            var totalSamplesRead = 0L
            var peakObserved = 0f

            try {
                while (isActive && captureGen.get() == myGen) {
                    val read = record.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (captureGen.get() != myGen) break
                        continue
                    }

                    totalSamplesRead += read
                    updateWaveformBars(readBuf, read, smoothed) { peak ->
                        if (peak > peakObserved) peakObserved = peak
                    }

                    // After ~0.88 s of pure digital zero, Samsung OneUI global mic privacy switch is likely off
                    if (totalSamplesRead >= 14_080 && peakObserved < 1e-6f) {
                        _micMutedWarning.value = true
                    } else if (peakObserved >= 1e-5f && _micMutedWarning.value) {
                        _micMutedWarning.value = false
                    }

                    onPcmChunk(readBuf.copyOf(read), read)
                }
            } finally {
                synchronized(recordLock) {
                    if (audioRecord === record) {
                        audioRecord = null
                    }
                }
                runCatching { record.stop() }
                runCatching { record.release() }
                _waveformBars.value = FloatArray(BAR_COUNT) { 0.08f }
            }
        }
    }

    fun stopCapture() {
        captureGen.incrementAndGet()
        val job = captureJob
        captureJob = null
        val rec = synchronized(recordLock) {
            val current = audioRecord
            audioRecord = null
            current
        }
        job?.cancel()
        if (rec != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { rec.stop() }
            }
        }
        _waveformBars.value = FloatArray(BAR_COUNT) { 0.08f }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferSizeBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .build()
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            candidate?.release()
        }
        return null
    }

    private inline fun updateWaveformBars(
        pcm: FloatArray,
        length: Int,
        smoothed: FloatArray,
        onPeak: (Float) -> Unit
    ) {
        val sliceSize = (length / BAR_COUNT).coerceAtLeast(1)
        var chunkPeak = 0f
        val next = FloatArray(BAR_COUNT)
        for (b in 0 until BAR_COUNT) {
            val start = b * sliceSize
            val end = minOf(length, start + sliceSize)
            var sumSq = 0.0
            for (i in start until end) {
                val s = pcm[i]
                val a = abs(s)
                if (a > chunkPeak) chunkPeak = a
                sumSq += (s * s).toDouble()
            }
            val count = (end - start).coerceAtLeast(1)
            val rms = sqrt(sumSq / count).toFloat()
            // Perceptual compression so quiet speech moves cleanly and loud speech doesn't peg
            val normalized = (sqrt(rms * 9.5f) * BAR_WEIGHTS[b]).coerceIn(0.07f, 1.0f)
            val alpha = if (normalized > smoothed[b]) 0.52f else 0.26f
            smoothed[b] = smoothed[b] + alpha * (normalized - smoothed[b])
            next[b] = smoothed[b]
        }
        onPeak(chunkPeak)
        _waveformBars.value = next
    }
}

package io.emansec.hex.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.emansec.hex.data.HapticStrength
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class HexFeedbackEngine(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val audioScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun onOrbTouchDown(strength: HapticStrength) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (trySinglePrimitive(
                    strength,
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    0.35f
                )
            ) return
        }
        vibrateFallbackOneShot(strength, 10L)
    }

    fun onEdgeSnap(strength: HapticStrength) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (trySinglePrimitive(
                    strength,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    0.45f
                )
            ) return
        }
        vibrateFallbackOneShot(strength, 12L)
    }

    fun onRecordingStart(strength: HapticStrength, playSound: Boolean) {
        var playedHaptic = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            playedHaptic = tryDualPrimitive(
                strength = strength,
                firstId = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                firstAmp = 0.65f,
                delayMs = 0,
                secondId = VibrationEffect.Composition.PRIMITIVE_CLICK,
                secondAmp = 0.85f
            )
        }
        if (!playedHaptic) {
            vibrateFallbackOneShot(strength, 24L)
        }
        if (playSound) {
            playSoftTone(freqStart = 420.0, freqEnd = 630.0, durationMs = 68, gain = 0.14f)
        }
    }

    fun onLockEngaged(strength: HapticStrength) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (trySinglePrimitive(
                    strength,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    1.0f
                )
            ) return
        }
        vibrateFallbackOneShot(strength, 22L)
    }

    fun onCancelThresholdCrossed(strength: HapticStrength) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (trySinglePrimitive(
                    strength,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    0.75f
                )
            ) return
        }
        vibrateFallbackOneShot(strength, 16L)
    }

    fun onInjectedToChat(strength: HapticStrength, playSound: Boolean) {
        var played = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            played = tryDualPrimitive(
                strength = strength,
                firstId = VibrationEffect.Composition.PRIMITIVE_TICK,
                firstAmp = 0.7f,
                delayMs = 50,
                secondId = VibrationEffect.Composition.PRIMITIVE_CLICK,
                secondAmp = 0.92f
            )
        }
        if (!played) {
            vibrateFallbackWaveform(strength, longArrayOf(0, 14, 45, 20))
        }
        if (playSound) {
            playSoftTone(freqStart = 587.33, freqEnd = 880.0, durationMs = 74, gain = 0.12f)
        }
    }

    fun onSavedToClipboard(strength: HapticStrength, playSound: Boolean) {
        var played = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            played = tryDualPrimitive(
                strength = strength,
                firstId = VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                firstAmp = 0.65f,
                delayMs = 85,
                secondId = VibrationEffect.Composition.PRIMITIVE_THUD,
                secondAmp = 0.65f
            )
        }
        if (!played) {
            vibrateFallbackWaveform(strength, longArrayOf(0, 18, 75, 24))
        }
        if (playSound) {
            playSoftTone(freqStart = 523.25, freqEnd = 659.25, durationMs = 78, gain = 0.11f)
        }
    }

    fun onCancelledOrError(strength: HapticStrength, playSound: Boolean) {
        var played = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            played = trySinglePrimitive(
                strength,
                VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                0.6f
            )
        }
        if (!played) {
            vibrateFallbackOneShot(strength, 30L)
        }
        if (playSound) {
            playSoftTone(freqStart = 340.0, freqEnd = 220.0, durationMs = 75, gain = 0.11f)
        }
    }

    private fun scaleForStrength(base: Float, strength: HapticStrength): Float = when (strength) {
        HapticStrength.OFF -> 0f
        HapticStrength.SUBTLE -> (base * 0.55f).coerceIn(0.1f, 1f)
        HapticStrength.STRONG -> base.coerceIn(0.15f, 1f)
    }

    private fun trySinglePrimitive(
        strength: HapticStrength,
        primitiveId: Int,
        amplitude: Float
    ): Boolean {
        if (strength == HapticStrength.OFF) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val vib = vibrator ?: return false
        if (!vib.hasVibrator()) return false
        if (!vib.areAllPrimitivesSupported(primitiveId)) return false
        val comp = VibrationEffect.startComposition()
        comp.addPrimitive(primitiveId, scaleForStrength(amplitude, strength))
        vib.vibrate(comp.compose())
        return true
    }

    private fun tryDualPrimitive(
        strength: HapticStrength,
        firstId: Int,
        firstAmp: Float,
        delayMs: Int,
        secondId: Int,
        secondAmp: Float
    ): Boolean {
        if (strength == HapticStrength.OFF) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val vib = vibrator ?: return false
        if (!vib.hasVibrator()) return false
        if (!vib.areAllPrimitivesSupported(firstId, secondId)) return false
        val comp = VibrationEffect.startComposition()
        comp.addPrimitive(firstId, scaleForStrength(firstAmp, strength))
        comp.addPrimitive(secondId, scaleForStrength(secondAmp, strength), delayMs)
        vib.vibrate(comp.compose())
        return true
    }

    private fun vibrateFallbackOneShot(strength: HapticStrength, durationMs: Long) {
        if (strength == HapticStrength.OFF) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val amp = if (strength == HapticStrength.SUBTLE) 90 else 185
        vib.vibrate(VibrationEffect.createOneShot(durationMs, amp))
    }

    private fun vibrateFallbackWaveform(strength: HapticStrength, timings: LongArray) {
        if (strength == HapticStrength.OFF) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        vib.vibrate(VibrationEffect.createWaveform(timings, -1))
    }

    private fun playSoftTone(freqStart: Double, freqEnd: Double, durationMs: Int, gain: Float) {
        audioScope.launch {
            runCatching {
                val sr = 24_000
                val samples = (sr * durationMs) / 1000
                val pcm = ShortArray(samples)
                var phase = 0.0
                for (i in 0 until samples) {
                    val t = i.toDouble() / samples.toDouble()
                    val freq = freqStart + (freqEnd - freqStart) * t
                    val env = 0.5 * (1.0 - cos(2.0 * PI * t))
                    phase += (2.0 * PI * freq) / sr
                    val value = sin(phase) * env * gain
                    pcm[i] = (value * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                delay(durationMs.toLong() + 35L)
                track.release()
            }
        }
    }
}

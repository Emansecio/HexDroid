package io.emansec.hex.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HapticStrength(val label: String) {
    OFF("Desligado"),
    SUBTLE("Sutil"),
    STRONG("Tátil Forte")
}

data class HexSettings(
    val bubbleEnabled: Boolean = true,
    val activePackId: String = "en-es-it-pt",
    val languageMode: String = "AUTO", // AUTO, pt, en, es, it, fr, de
    val bubbleSizeDp: Int = 48, // 42, 48, 56
    val autoDimSeconds: Int = 30, // 0 = never, 15..120
    val tapToToggleLock: Boolean = true,
    val alwaysCopyClipboard: Boolean = true,
    val onlyShowWhenInputFocused: Boolean = false,
    val liveStreamingPreview: Boolean = true,
    val fillerCleanup: Boolean = false,
    val autoLearnVocabulary: Boolean = true,
    val soundCues: Boolean = true,
    val hapticStrength: HapticStrength = HapticStrength.STRONG,
    val dockedRight: Boolean = true,
    val verticalFraction: Float = 0.46f
)

class HexPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("hex_android_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readFromDisk())
    val settings: StateFlow<HexSettings> = _settings.asStateFlow()

    fun update(transform: (HexSettings) -> HexSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        writeToDisk(next)
    }

    private fun readFromDisk(): HexSettings {
        val hapticRaw = prefs.getString("haptic_strength", HapticStrength.STRONG.name)
        val haptic = runCatching { HapticStrength.valueOf(hapticRaw ?: "STRONG") }
            .getOrDefault(HapticStrength.STRONG)
        return HexSettings(
            bubbleEnabled = prefs.getBoolean("bubble_enabled", true),
            activePackId = prefs.getString("active_pack_id", "en-es-it-pt") ?: "en-es-it-pt",
            languageMode = prefs.getString("language_mode", "AUTO") ?: "AUTO",
            bubbleSizeDp = prefs.getInt("bubble_size_dp", 48).coerceIn(38, 64),
            autoDimSeconds = prefs.getInt("auto_dim_seconds", 30).coerceIn(0, 180),
            tapToToggleLock = prefs.getBoolean("tap_to_toggle_lock", true),
            alwaysCopyClipboard = prefs.getBoolean("always_copy_clipboard", true),
            onlyShowWhenInputFocused = prefs.getBoolean("only_show_when_input_focused", false),
            liveStreamingPreview = prefs.getBoolean("live_streaming_preview", true),
            fillerCleanup = prefs.getBoolean("filler_cleanup", false),
            autoLearnVocabulary = prefs.getBoolean("auto_learn_vocabulary", true),
            soundCues = prefs.getBoolean("sound_cues", true),
            hapticStrength = haptic,
            dockedRight = prefs.getBoolean("docked_right", true),
            verticalFraction = prefs.getFloat("vertical_fraction", 0.46f).coerceIn(0.08f, 0.88f)
        )
    }

    private fun writeToDisk(s: HexSettings) {
        prefs.edit()
            .putBoolean("bubble_enabled", s.bubbleEnabled)
            .putString("active_pack_id", s.activePackId)
            .putString("language_mode", s.languageMode)
            .putInt("bubble_size_dp", s.bubbleSizeDp)
            .putInt("auto_dim_seconds", s.autoDimSeconds)
            .putBoolean("tap_to_toggle_lock", s.tapToToggleLock)
            .putBoolean("always_copy_clipboard", s.alwaysCopyClipboard)
            .putBoolean("only_show_when_input_focused", s.onlyShowWhenInputFocused)
            .putBoolean("live_streaming_preview", s.liveStreamingPreview)
            .putBoolean("filler_cleanup", s.fillerCleanup)
            .putBoolean("auto_learn_vocabulary", s.autoLearnVocabulary)
            .putBoolean("sound_cues", s.soundCues)
            .putString("haptic_strength", s.hapticStrength.name)
            .putBoolean("docked_right", s.dockedRight)
            .putFloat("vertical_fraction", s.verticalFraction)
            .apply()
    }
}

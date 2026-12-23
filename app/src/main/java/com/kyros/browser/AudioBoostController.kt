package com.kyros.browser

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

enum class AudioPreset(val label: String, val badge: String) {
    CINEMA("Cinema Punch (+7 dB)", "♪ Cinema"),
    MUSIC("Music Bass+ (Deep)", "♪ Bass+"),
    VOICE("Clear Dialogue (+8 dB)", "♪ Voice"),
    OFF("Standard (Flat)", "♪ Off")
}

data class AudioApplyStatus(
    val hwFxActive: Boolean,
    val message: String,
    val volumePercent: Int
)

/**
 * Native Android TV audio controller combining:
 *  - Strong LoudnessEnhancer (+6 to +8 dB), BassBoost, and 5-band Equalizer presets
 *    (when permitted by the TV's audio HAL)
 *  - Live system media volume inspection/control (always works on every TV)
 *  - Honest firmware status reporting so presets never silently fail
 */
class AudioBoostController(context: Context? = null) {
    private val audioManager: AudioManager? =
        context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var loudness: LoudnessEnhancer? = null
    private var bassBoost: BassBoost? = null
    private var equalizer: Equalizer? = null

    var isSupported: Boolean = false
        private set

    var currentPreset: AudioPreset = AudioPreset.CINEMA
        private set

    fun getVolumePercent(): Int {
        val am = audioManager ?: return 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (cur * 100) / max
    }

    fun adjustVolumePercent(deltaPercent: Int): Int {
        val am = audioManager ?: return 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = (cur + Math.round(max * (deltaPercent / 100f))).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return (target * 100) / max
    }

    fun applyPreset(preset: AudioPreset): AudioApplyStatus {
        currentPreset = preset
        val vol = getVolumePercent()
        if (preset == AudioPreset.OFF) {
            setEnabled(false)
            return AudioApplyStatus(false, "Flat audio • TV Vol $vol%", vol)
        }

        ensureInitialized()
        if (!isSupported) {
            return AudioApplyStatus(
                false,
                "TV firmware locks global EQ — use TV Vol ($vol%) controls below",
                vol
            )
        }

        var enabledAny: Boolean
        try {
            when (preset) {
                AudioPreset.CINEMA -> {
                    loudness?.setTargetGain(700) // +7.0 dB
                    bassBoost?.setStrength(650.toShort())
                    applyEqCurve(lowBoost = 600, midBoost = 150, highBoost = 500)
                }
                AudioPreset.MUSIC -> {
                    loudness?.setTargetGain(600) // +6.0 dB
                    bassBoost?.setStrength(900.toShort())
                    applyEqCurve(lowBoost = 850, midBoost = 50, highBoost = 700)
                }
                AudioPreset.VOICE -> {
                    loudness?.setTargetGain(800) // +8.0 dB
                    bassBoost?.setStrength(150.toShort())
                    applyEqCurve(lowBoost = -200, midBoost = 750, highBoost = 400)
                }
                AudioPreset.OFF -> Unit
            }
            enabledAny = setEnabled(true)
        } catch (_: Exception) {
            enabledAny = false
        }

        return if (enabledAny) {
            AudioApplyStatus(true, "HW Audio Boost active • ${preset.label} • Vol $vol%", vol)
        } else {
            AudioApplyStatus(
                false,
                "TV speaker HAL blocked preset • use Volume Boost ($vol%) below",
                vol
            )
        }
    }

    private fun ensureInitialized() {
        if (loudness != null || bassBoost != null || equalizer != null) return
        try {
            loudness = LoudnessEnhancer(0)
            isSupported = true
        } catch (_: Exception) {
        }
        try {
            bassBoost = BassBoost(0, 0)
            isSupported = true
        } catch (_: Exception) {
        }
        try {
            equalizer = Equalizer(0, 0)
            isSupported = true
        } catch (_: Exception) {
        }
    }

    private fun applyEqCurve(lowBoost: Int, midBoost: Int, highBoost: Int) {
        val eq = equalizer ?: return
        val bands = eq.numberOfBands.toInt()
        if (bands <= 0) return
        val range = eq.bandLevelRange
        val minLv = range[0].toInt()
        val maxLv = range[1].toInt()

        for (i in 0 until bands) {
            val freqHz = eq.getCenterFreq(i.toShort()) / 1000
            val target = when {
                freqHz <= 250 -> lowBoost
                freqHz <= 2500 -> midBoost
                else -> highBoost
            }.coerceIn(minLv, maxLv)
            eq.setBandLevel(i.toShort(), target.toShort())
        }
    }

    private fun setEnabled(enabled: Boolean): Boolean {
        var ok = false
        try {
            loudness?.let {
                it.enabled = enabled
                if (it.enabled == enabled) ok = true
            }
        } catch (_: Exception) {
        }
        try {
            bassBoost?.let {
                it.enabled = enabled
                if (it.enabled == enabled) ok = true
            }
        } catch (_: Exception) {
        }
        try {
            equalizer?.let {
                it.enabled = enabled
                if (it.enabled == enabled) ok = true
            }
        } catch (_: Exception) {
        }
        return ok
    }

    fun release() {
        try {
            loudness?.release()
        } catch (_: Exception) {
        }
        try {
            bassBoost?.release()
        } catch (_: Exception) {
        }
        try {
            equalizer?.release()
        } catch (_: Exception) {
        }
        loudness = null
        bassBoost = null
        equalizer = null
        isSupported = false
    }
}

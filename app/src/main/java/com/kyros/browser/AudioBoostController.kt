package com.kyros.browser

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

enum class AudioPreset(val label: String, val badge: String) {
    CINEMA("Cinema Lively", "♪ Cinema"),
    MUSIC("Music Bass+", "♪ Music+"),
    VOICE("Clear Voice", "♪ Voice"),
    OFF("Standard (Off)", "♪ Off")
}

/**
 * Native Android TV audio enhancer for lively, richer stream playback.
 * Uses Android's built-in audiofx (LoudnessEnhancer, BassBoost, Equalizer) so it
 * enhances YouTube, YouTube Music, HLS, and MP4 streams WITHOUT muting cross-origin
 * video elements (unlike naive Web Audio createMediaElementSource wrappers).
 *
 * Gracefully degrades on TV firmware that restricts global audio session 0.
 */
class AudioBoostController {
    private var loudness: LoudnessEnhancer? = null
    private var bassBoost: BassBoost? = null
    private var equalizer: Equalizer? = null

    var isSupported: Boolean = false
        private set

    var currentPreset: AudioPreset = AudioPreset.CINEMA
        private set

    fun applyPreset(preset: AudioPreset): Boolean {
        currentPreset = preset
        if (preset == AudioPreset.OFF) {
            setEnabled(false)
            return true
        }

        ensureInitialized()
        if (!isSupported) return false

        return try {
            when (preset) {
                AudioPreset.CINEMA -> {
                    loudness?.setTargetGain(400) // +4.0 dB warm fullness
                    bassBoost?.setStrength(380.toShort())
                    applyEqCurve(lowBoost = 220, midBoost = 80, highBoost = 200)
                }
                AudioPreset.MUSIC -> {
                    loudness?.setTargetGain(320) // +3.2 dB punch
                    bassBoost?.setStrength(580.toShort())
                    applyEqCurve(lowBoost = 320, midBoost = 40, highBoost = 280)
                }
                AudioPreset.VOICE -> {
                    loudness?.setTargetGain(480) // +4.8 dB speech lift
                    bassBoost?.setStrength(120.toShort())
                    applyEqCurve(lowBoost = -80, midBoost = 280, highBoost = 160)
                }
                AudioPreset.OFF -> Unit
            }
            setEnabled(true)
            true
        } catch (_: Exception) {
            false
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

    private fun setEnabled(enabled: Boolean) {
        try {
            loudness?.enabled = enabled
        } catch (_: Exception) {
        }
        try {
            bassBoost?.enabled = enabled
        } catch (_: Exception) {
        }
        try {
            equalizer?.enabled = enabled
        } catch (_: Exception) {
        }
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

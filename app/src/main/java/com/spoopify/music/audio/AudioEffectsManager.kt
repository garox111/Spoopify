package com.spoopify.music.audio

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import com.spoopify.music.domain.model.EqualizerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages real Android Equalizer, BassBoost, and LoudnessEnhancer effects
 * attached to ExoPlayer's active audioSessionId.
 * Gracefully degrades if the device audio HAL does not support an effect.
 */
class AudioEffectsManager {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentSessionId: Int = 0

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    @Synchronized
    fun attachToAudioSession(
        audioSessionId: Int,
        eqEnabled: Boolean,
        presetIndex: Int,
        savedBandLevels: List<Int>,
        bassStrength: Int,
        normalizationEnabled: Boolean,
        trackReplayGainDb: Float?
    ) {
        if (audioSessionId == 0) return
        if (audioSessionId != currentSessionId) {
            releaseEffects()
            currentSessionId = audioSessionId
            initEffects(audioSessionId)
        }
        applySettings(eqEnabled, presetIndex, savedBandLevels, bassStrength, normalizationEnabled, trackReplayGainDb)
    }

    private fun initEffects(sessionId: Int) {
        try {
            val eq = Equalizer(0, sessionId)
            equalizer = eq
        } catch (_: Throwable) {
            equalizer = null
        }

        try {
            val bb = BassBoost(0, sessionId)
            bassBoost = bb
        } catch (_: Throwable) {
            bassBoost = null
        }

        try {
            loudnessEnhancer = LoudnessEnhancer(sessionId)
        } catch (_: Throwable) {
            loudnessEnhancer = null
        }

        publishState()
    }

    @Synchronized
    fun applySettings(
        eqEnabled: Boolean,
        presetIndex: Int,
        savedBandLevels: List<Int>,
        bassStrength: Int,
        normalizationEnabled: Boolean,
        trackReplayGainDb: Float?
    ) {
        equalizer?.let { eq ->
            runCatching {
                eq.enabled = eqEnabled
                val bands = eq.numberOfBands.toInt()
                if (presetIndex in 0 until eq.numberOfPresets.toInt() && savedBandLevels.isEmpty()) {
                    eq.usePreset(presetIndex.toShort())
                } else if (savedBandLevels.size == bands) {
                    val range = eq.bandLevelRange
                    for (b in 0 until bands) {
                        val clamped = savedBandLevels[b].coerceIn(range[0].toInt(), range[1].toInt())
                        eq.setBandLevel(b.toShort(), clamped.toShort())
                    }
                } else if (presetIndex in 0 until eq.numberOfPresets.toInt()) {
                    eq.usePreset(presetIndex.toShort())
                }
            }
        }

        bassBoost?.let { bb ->
            runCatching {
                if (bb.strengthSupported) {
                    bb.enabled = bassStrength > 0
                    bb.setStrength(bassStrength.coerceIn(0, 1000).toShort())
                }
            }
        }

        loudnessEnhancer?.let { le ->
            runCatching {
                if (normalizationEnabled) {
                    // Apply ReplayGain if tagged, otherwise gentle +2.5 dB loudness leveling
                    val targetGainMb = if (trackReplayGainDb != null) {
                        (trackReplayGainDb * 100f).toInt().coerceIn(-1200, 1000)
                    } else {
                        250
                    }
                    le.setTargetGain(targetGainMb)
                    le.enabled = true
                } else {
                    le.enabled = false
                }
            }
        }

        publishState(presetIndex)
    }

    @Synchronized
    fun setBandLevel(bandIndex: Int, levelMb: Int): List<Int> {
        val eq = equalizer ?: return emptyList()
        runCatching {
            val range = eq.bandLevelRange
            val clamped = levelMb.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
            eq.setBandLevel(bandIndex.toShort(), clamped)
        }
        publishState(-1)
        return _state.value.bandLevelsMb
    }

    @Synchronized
    fun usePreset(presetIndex: Int): List<Int> {
        val eq = equalizer ?: return emptyList()
        runCatching {
            if (presetIndex in 0 until eq.numberOfPresets.toInt()) {
                eq.usePreset(presetIndex.toShort())
            }
        }
        publishState(presetIndex)
        return _state.value.bandLevelsMb
    }

    private fun publishState(overridePresetIndex: Int? = null) {
        val eq = equalizer
        val bb = bassBoost
        if (eq == null) {
            _state.value = EqualizerState(
                isAvailable = false,
                bassBoostAvailable = bb?.strengthSupported == true
            )
            return
        }
        val bands = eq.numberOfBands.toInt()
        val range = eq.bandLevelRange
        val freqs = (0 until bands).map { eq.getCenterFreq(it.toShort()) / 1000 }
        val levels = (0 until bands).map { eq.getBandLevel(it.toShort()).toInt() }
        val presets = (0 until eq.numberOfPresets.toInt()).map { eq.getPresetName(it.toShort()) }
        val currentPreset = overridePresetIndex ?: runCatching { eq.currentPreset.toInt() }.getOrDefault(-1)

        _state.value = EqualizerState(
            isAvailable = true,
            enabled = eq.enabled,
            bandCount = bands,
            minLevelMb = range[0].toInt(),
            maxLevelMb = range[1].toInt(),
            bandCenterFreqHz = freqs,
            bandLevelsMb = levels,
            presets = presets,
            currentPresetIndex = currentPreset,
            bassBoostAvailable = bb?.strengthSupported == true,
            bassBoostStrength = bb?.roundedStrength?.toInt() ?: 0
        )
    }

    @Synchronized
    fun releaseEffects() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
        currentSessionId = 0
        _state.value = EqualizerState()
    }
}

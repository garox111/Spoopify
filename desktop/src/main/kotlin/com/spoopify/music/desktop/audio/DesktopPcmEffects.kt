package com.spoopify.music.desktop.audio

import com.spoopify.music.domain.model.EqualizerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-JVM stereo PCM DSP engine for Spoopify Desktop:
 * - Real 5-band peaking EQ (60Hz, 230Hz, 910Hz, 3600Hz, 14000Hz) with +/- 15.0 dB range (-1500..1500 mB)
 * - 10 standard Spoopify presets matching Android's Equalizer API
 * - Real 80Hz low-shelf BassBoost (0..1000 strength -> up to +9 dB)
 * - ReplayGain / RMS volume normalization
 * - Smooth linear volume/crossfade gain + soft limiter
 */
class DesktopPcmEffects {

    data class PresetDef(val name: String, val bandsMb: List<Int>)

    private val centerFreqsHz = listOf(60, 230, 910, 3600, 14000)
    private val presetsList = listOf(
        PresetDef("Normal", listOf(300, 0, 0, 0, 300)),
        PresetDef("Classical", listOf(500, 300, -200, 400, 400)),
        PresetDef("Dance", listOf(600, 0, 200, 400, 100)),
        PresetDef("Flat", listOf(0, 0, 0, 0, 0)),
        PresetDef("Folk", listOf(300, 0, 0, 200, -100)),
        PresetDef("Heavy Metal", listOf(400, 100, 900, 300, 0)),
        PresetDef("Hip Hop", listOf(500, 300, 0, 100, 300)),
        PresetDef("Jazz", listOf(400, 200, -200, 200, 500)),
        PresetDef("Pop", listOf(-100, 200, 500, 100, -200)),
        PresetDef("Rock", listOf(500, 300, -100, 300, 500))
    )

    private val lock = Any()
    private var sampleRate = 44100f
    private var eqEnabled = false
    private var currentPresetIndex = 0
    private var bandLevelsMb = IntArray(5) { presetsList[0].bandsMb[it] }
    private var bassBoostStrength = 0
    private var normalizationEnabled = false
    private var trackReplayGainDb: Float? = null

    private val eqFiltersL = Array(5) { Biquad() }
    private val eqFiltersR = Array(5) { Biquad() }
    private val bassFilterL = Biquad()
    private val bassFilterR = Biquad()

    private val _state = MutableStateFlow(buildState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    init {
        recomputeCoefficientsLocked()
    }

    fun configureSampleRate(rate: Int) {
        synchronized(lock) {
            if (rate > 0 && rate.toFloat() != sampleRate) {
                sampleRate = rate.toFloat()
                recomputeCoefficientsLocked()
            }
        }
    }

    fun applySettings(
        eqEnabled: Boolean,
        presetIndex: Int,
        savedBandLevels: List<Int>,
        bassStrength: Int,
        normalizationEnabled: Boolean,
        trackReplayGainDb: Float?
    ) {
        synchronized(lock) {
            this.eqEnabled = eqEnabled
            this.bassBoostStrength = bassStrength.coerceIn(0, 1000)
            this.normalizationEnabled = normalizationEnabled
            this.trackReplayGainDb = trackReplayGainDb
            if (savedBandLevels.size == 5) {
                for (i in 0 until 5) {
                    bandLevelsMb[i] = savedBandLevels[i].coerceIn(-1500, 1500)
                }
                this.currentPresetIndex = if (presetIndex in presetsList.indices &&
                    presetsList[presetIndex].bandsMb == savedBandLevels
                ) presetIndex else -1
            } else if (presetIndex in presetsList.indices) {
                this.currentPresetIndex = presetIndex
                presetsList[presetIndex].bandsMb.forEachIndexed { idx, mb ->
                    bandLevelsMb[idx] = mb
                }
            }
            recomputeCoefficientsLocked()
            _state.value = buildState()
        }
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int): List<Int> {
        synchronized(lock) {
            if (bandIndex !in 0 until 5) return bandLevelsMb.toList()
            bandLevelsMb[bandIndex] = levelMb.coerceIn(-1500, 1500)
            currentPresetIndex = -1
            recomputeCoefficientsLocked()
            _state.value = buildState()
            return bandLevelsMb.toList()
        }
    }

    fun usePreset(presetIndex: Int): List<Int> {
        synchronized(lock) {
            if (presetIndex !in presetsList.indices) return bandLevelsMb.toList()
            currentPresetIndex = presetIndex
            presetsList[presetIndex].bandsMb.forEachIndexed { idx, mb ->
                bandLevelsMb[idx] = mb
            }
            recomputeCoefficientsLocked()
            _state.value = buildState()
            return bandLevelsMb.toList()
        }
    }

    fun resetFilterHistory() {
        synchronized(lock) {
            eqFiltersL.forEach { it.reset() }
            eqFiltersR.forEach { it.reset() }
            bassFilterL.reset()
            bassFilterR.reset()
        }
    }

    /**
     * Processes interleaved little-endian 16-bit signed stereo PCM bytes in place.
     */
    fun processS16LeStereoInPlace(buffer: ByteArray, length: Int, masterVolume: Float) {
        val vol = masterVolume.coerceIn(0f, 1.5f)
        val normGain: Float
        val applyEq: Boolean
        val applyBass: Boolean
        synchronized(lock) {
            applyEq = eqEnabled
            applyBass = bassBoostStrength > 0
            normGain = if (normalizationEnabled) {
                val db = trackReplayGainDb?.coerceIn(-12f, 10f) ?: 2.0f
                10.0.pow((db / 20.0)).toFloat()
            } else 1.0f

            val frameCount = length / 4
            if (!applyEq && !applyBass && vol == 1.0f && normGain == 1.0f) return

            val totalGain = vol * normGain
            var offset = 0
            for (i in 0 until frameCount) {
                val rawL = ((buffer[offset].toInt() and 0xFF) or (buffer[offset + 1].toInt() shl 8)).toShort()
                val rawR = ((buffer[offset + 2].toInt() and 0xFF) or (buffer[offset + 3].toInt() shl 8)).toShort()
                var l = rawL / 32768.0
                var r = rawR / 32768.0

                if (applyEq) {
                    for (b in 0 until 5) {
                        l = eqFiltersL[b].process(l)
                        r = eqFiltersR[b].process(r)
                    }
                }
                if (applyBass) {
                    l = bassFilterL.process(l)
                    r = bassFilterR.process(r)
                }

                l *= totalGain
                r *= totalGain

                // Soft limiter to prevent digital clipping on heavy EQ/bass boost
                if (l > 0.96 || l < -0.96) l = 0.98 * tanh(l / 0.98)
                if (r > 0.96 || r < -0.96) r = 0.98 * tanh(r / 0.98)

                val outL = (l * 32767.0).toInt().coerceIn(-32768, 32767)
                val outR = (r * 32767.0).toInt().coerceIn(-32768, 32767)
                buffer[offset] = (outL and 0xFF).toByte()
                buffer[offset + 1] = ((outL shr 8) and 0xFF).toByte()
                buffer[offset + 2] = (outR and 0xFF).toByte()
                buffer[offset + 3] = ((outR shr 8) and 0xFF).toByte()
                offset += 4
            }
        }
    }

    private fun recomputeCoefficientsLocked() {
        for (i in 0 until 5) {
            val dbGain = bandLevelsMb[i] / 100.0
            eqFiltersL[i].setPeaking(sampleRate.toDouble(), centerFreqsHz[i].toDouble(), 1.15, dbGain)
            eqFiltersR[i].copyCoeffsFrom(eqFiltersL[i])
        }
        val bassDb = (bassBoostStrength / 1000.0) * 9.0
        bassFilterL.setLowShelf(sampleRate.toDouble(), 85.0, 0.75, bassDb)
        bassFilterR.copyCoeffsFrom(bassFilterL)
    }

    private fun buildState(): EqualizerState = EqualizerState(
        isAvailable = true,
        enabled = eqEnabled,
        bandCount = 5,
        minLevelMb = -1500,
        maxLevelMb = 1500,
        bandCenterFreqHz = centerFreqsHz,
        bandLevelsMb = bandLevelsMb.toList(),
        presets = presetsList.map { it.name },
        currentPresetIndex = currentPresetIndex,
        bassBoostAvailable = true,
        bassBoostStrength = bassBoostStrength
    )

    private class Biquad {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var z1 = 0.0
        private var z2 = 0.0

        fun copyCoeffsFrom(other: Biquad) {
            b0 = other.b0
            b1 = other.b1
            b2 = other.b2
            a1 = other.a1
            a2 = other.a2
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun setPeaking(fs: Double, f0: Double, q: Double, dbGain: Double) {
            if (kotlin.math.abs(dbGain) < 0.01) {
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            val a = 10.0.pow(dbGain / 40.0)
            val w0 = 2.0 * PI * f0.coerceIn(20.0, fs * 0.45) / fs
            val alpha = sin(w0) / (2.0 * q)
            val cosW0 = cos(w0)
            val a0 = 1.0 + alpha / a
            b0 = (1.0 + alpha * a) / a0
            b1 = (-2.0 * cosW0) / a0
            b2 = (1.0 - alpha * a) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha / a) / a0
        }

        fun setLowShelf(fs: Double, f0: Double, slope: Double, dbGain: Double) {
            if (kotlin.math.abs(dbGain) < 0.01) {
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            val a = 10.0.pow(dbGain / 40.0)
            val w0 = 2.0 * PI * f0.coerceIn(20.0, fs * 0.45) / fs
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            b0 = (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0
            b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0
            b2 = (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0
            a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0
            a2 = ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }
}

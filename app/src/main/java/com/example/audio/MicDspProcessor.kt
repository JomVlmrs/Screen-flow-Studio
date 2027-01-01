package com.example.audio

import com.example.data.RecorderSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Immutable snapshot of user-configured microphone DSP filter settings.
 * Shared across [LiveMicMonitor], [com.example.service.ScreenRecordService],
 * and [com.example.service.GamingCaptureEngine].
 */
data class MicFilterParams(
    val noiseSuppressionEnabled: Boolean = true,
    val strongNoiseCut: Boolean = false,
    val noiseGateEnabled: Boolean = false,
    val noiseGateOpenThresholdDb: Float = -34f,
    val noiseGateCloseThresholdDb: Float = -42f,
    val compressorEnabled: Boolean = false,
    val compressorRatio: Float = 3.0f,
    val compressorThresholdDb: Float = -18f,
    val limiterEnabled: Boolean = true,
    val limiterThresholdDb: Float = -2.0f,
    val equalizerBassBoostDb: Float = 0.0f,
    val equalizerTrebleBoostDb: Float = 0.0f,
    val gainDb: Float = 0.0f
) {
    companion object {
        fun fromSettings(settings: RecorderSettings): MicFilterParams {
            val openDb = settings.noiseGateOpenThreshold.coerceIn(-60f, -6f)
            val closeDb = settings.noiseGateCloseThreshold.coerceIn(-66f, (openDb - 2f).coerceAtLeast(-66f))
            return MicFilterParams(
                noiseSuppressionEnabled = settings.noiseSuppressionEnabled,
                strongNoiseCut = settings.noiseSuppressionMethod.contains("120", ignoreCase = true) ||
                    settings.noiseSuppressionMethod.contains("Strong", ignoreCase = true) ||
                    settings.noiseSuppressionMethod.contains("Speex", ignoreCase = true),
                noiseGateEnabled = settings.noiseGateEnabled,
                noiseGateOpenThresholdDb = openDb,
                noiseGateCloseThresholdDb = closeDb,
                compressorEnabled = settings.compressorEnabled,
                compressorRatio = settings.compressorRatio.coerceIn(1.5f, 12f),
                compressorThresholdDb = settings.compressorThreshold.coerceIn(-40f, -2f),
                limiterEnabled = settings.limiterEnabled,
                limiterThresholdDb = settings.limiterThreshold.coerceIn(-12f, -0.5f),
                equalizerBassBoostDb = settings.equalizerBassBoost.coerceIn(-6f, 6f),
                equalizerTrebleBoostDb = settings.equalizerTrebleBoost.coerceIn(-6f, 6f),
                gainDb = settings.gainDb.coerceIn(-12f, 12f)
            )
        }
    }
}

/**
 * Lightweight, allocation-free, click-free microphone DSP processor.
 *
 * Uses millisecond-scale exponential envelopes (never per-sample hard stepping)
 * and hysteresis hold times so wireless/Bluetooth and built-in mics stay smooth
 * with zero gate chattering, zero DC pop, and zero denormal/NaN instability.
 */
class MicDspProcessor(sampleRate: Int) {
    private val safeRate = sampleRate.coerceIn(8_000, 96_000).toFloat()

    // 1st-order HPF coefficients (120 Hz strong cut / 80 Hz hum filter / 20 Hz DC blocker)
    private val hpf120Alpha = exp((-2.0 * PI * 120.0) / safeRate).toFloat()
    private val hpf80Alpha = exp((-2.0 * PI * 80.0) / safeRate).toFloat()
    private val hpf20Alpha = exp((-2.0 * PI * 20.0) / safeRate).toFloat()

    // 1-pole low-pass cutoff at ~260 Hz for stable 2-band tilt EQ
    private val eqLowAlpha = (1.0 - exp((-2.0 * PI * 260.0) / safeRate)).toFloat()

    // True millisecond-scale envelope coefficients (eliminates chattering/buzz)
    private val gateAttackCoeff = (1.0 - exp(-1.0 / (safeRate * 0.008))).toFloat() // 8 ms
    private val gateReleaseCoeff = (1.0 - exp(-1.0 / (safeRate * 0.140))).toFloat() // 140 ms
    private val gateHoldSamples = (safeRate * 0.120f).toInt().coerceAtLeast(1) // 120 ms

    private val envAttackCoeff = (1.0 - exp(-1.0 / (safeRate * 0.006))).toFloat() // 6 ms
    private val envReleaseCoeff = (1.0 - exp(-1.0 / (safeRate * 0.120))).toFloat() // 120 ms

    private val compGainAttackCoeff = (1.0 - exp(-1.0 / (safeRate * 0.010))).toFloat() // 10 ms
    private val compGainReleaseCoeff = (1.0 - exp(-1.0 / (safeRate * 0.140))).toFloat() // 140 ms

    private var hpfX1 = 0f
    private var hpfY1 = 0f
    private var eqLowState = 0f

    private var gateEnvelope = 0f
    private var gateGain = 1f
    private var gateIsOpen = true
    private var gateHoldCounter = 0

    private var compEnvelope = 0f
    private var compGain = 1f

    fun reset() {
        hpfX1 = 0f
        hpfY1 = 0f
        eqLowState = 0f
        gateEnvelope = 0f
        gateGain = 1f
        gateIsOpen = true
        gateHoldCounter = 0
        compEnvelope = 0f
        compGain = 1f
    }

    /**
     * Processes a single PCM sample (in [-32768f, 32767f] scale) and returns the processed float.
     */
    fun processSample(rawSample: Float, params: MicFilterParams): Float {
        // 1. High-pass filter (80/120 Hz hum/rumble cut when NS enabled, 20 Hz DC blocker otherwise)
        val hpAlpha = when {
            !params.noiseSuppressionEnabled -> hpf20Alpha
            params.strongNoiseCut -> hpf120Alpha
            else -> hpf80Alpha
        }
        var y = hpAlpha * (hpfY1 + rawSample - hpfX1)
        if (!y.isFinite() || abs(y) < 1e-6f) y = 0f
        hpfX1 = if (rawSample.isFinite()) rawSample else 0f
        hpfY1 = y

        // 2. Smooth 2-band tilt EQ (bypasses completely when flat)
        if (abs(params.equalizerBassBoostDb) > 0.05f || abs(params.equalizerTrebleBoostDb) > 0.05f) {
            eqLowState += eqLowAlpha * (y - eqLowState)
            if (!eqLowState.isFinite() || abs(eqLowState) < 1e-6f) eqLowState = 0f
            val lowBand = eqLowState
            val highBand = y - lowBand
            val bassScale = dbToLinear(params.equalizerBassBoostDb) - 1f
            val trebleScale = dbToLinear(params.equalizerTrebleBoostDb) - 1f
            y = y + (lowBand * bassScale * 0.65f) + (highBand * trebleScale * 0.55f)
        }

        // 3. Input gain (dB)
        if (abs(params.gainDb) > 0.05f) {
            y *= dbToLinear(params.gainDb)
        }

        val absY = abs(y)

        // 4. Smooth hysteresis noise gate (only when enabled)
        if (params.noiseGateEnabled) {
            val envCoeff = if (absY > gateEnvelope) envAttackCoeff else envReleaseCoeff
            gateEnvelope += (absY - gateEnvelope) * envCoeff
            if (!gateEnvelope.isFinite() || gateEnvelope < 1e-6f) gateEnvelope = 0f

            val openAmp = dbToLinear(params.noiseGateOpenThresholdDb) * 32768f
            val closeThreshold = params.noiseGateCloseThresholdDb.coerceAtMost(params.noiseGateOpenThresholdDb - 2f)
            val closeAmp = dbToLinear(closeThreshold) * 32768f

            if (gateEnvelope >= openAmp) {
                gateIsOpen = true
                gateHoldCounter = gateHoldSamples
            } else if (gateIsOpen) {
                if (gateEnvelope < closeAmp) {
                    if (gateHoldCounter > 0) {
                        gateHoldCounter--
                    } else {
                        gateIsOpen = false
                    }
                } else {
                    gateHoldCounter = gateHoldSamples
                }
            }

            // Attenuate gently to ~ -30 dB instead of hard zero so speech tails stay natural
            val targetGateGain = if (gateIsOpen) 1f else 0.03f
            val gCoeff = if (targetGateGain > gateGain) gateAttackCoeff else gateReleaseCoeff
            gateGain += (targetGateGain - gateGain) * gCoeff
            y *= gateGain
        } else if (gateGain < 0.999f) {
            // Smoothly return gate gain to unity if user disables gate mid-session
            gateGain += (1f - gateGain) * gateAttackCoeff
            y *= gateGain
        }

        // 5. Smooth soft-knee compressor (only when enabled)
        if (params.compressorEnabled) {
            val absComp = abs(y)
            val envCoeff = if (absComp > compEnvelope) envAttackCoeff else envReleaseCoeff
            compEnvelope += (absComp - compEnvelope) * envCoeff
            if (!compEnvelope.isFinite() || compEnvelope < 1e-6f) compEnvelope = 0f

            val envDb = if (compEnvelope > 1f) {
                (20.0 * log10((compEnvelope / 32768.0).coerceAtLeast(1e-6))).toFloat()
            } else {
                -96f
            }
            val overDb = envDb - params.compressorThresholdDb
            val targetCompGain = if (overDb > 0f) {
                val ratio = params.compressorRatio.coerceAtLeast(1.1f)
                val reductionDb = overDb * (1f - (1f / ratio))
                dbToLinear(-reductionDb)
            } else {
                1f
            }
            val cCoeff = if (targetCompGain < compGain) compGainAttackCoeff else compGainReleaseCoeff
            compGain += (targetCompGain - compGain) * cCoeff
            y *= compGain
        } else if (compGain < 0.999f) {
            compGain += (1f - compGain) * compGainReleaseCoeff
            y *= compGain
        }

        // 6. Soft-knee limiter (prevents harsh digital wrap/clipping buzz)
        if (params.limiterEnabled) {
            val thresholdAmp = (dbToLinear(params.limiterThresholdDb) * 32767f).coerceIn(8000f, 31500f)
            return softLimitFloat(y, thresholdAmp)
        }
        return y.coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat())
    }

    companion object {
        fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

        fun softLimitFloat(sample: Float, threshold: Float = 28000f): Float {
            if (!sample.isFinite()) return 0f
            val absVal = abs(sample)
            if (absVal <= threshold) return sample
            val excess = absVal - threshold
            val headroom = (32767f - threshold).coerceAtLeast(256f)
            val compressed = threshold + (excess / (1f + excess / headroom))
            val signed = if (sample >= 0f) compressed else -compressed
            return signed.coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat())
        }

        fun softLimitToShortInt(sample: Float, threshold: Float = 28000f): Int {
            return softLimitFloat(sample, threshold)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        }
    }
}

/**
 * Perceptual audio fader taper (0f..1f slider -> 0f..1f linear amplitude gain).
 * Maps 100% -> 0 dB, 80% -> -3.4 dB, 50% -> -10.5 dB (perceived half loudness),
 * 40% -> -13.9 dB, 25% -> -21.1 dB, 10% -> -35.0 dB, and 0% -> silence.
 */
fun volumeSliderToGain(slider: Float): Float {
    val clamped = slider.coerceIn(0f, 1f)
    if (clamped <= 0.001f) return 0f
    return clamped.pow(1.75f)
}


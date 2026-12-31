// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 背景音压低 DSP tier: Mid/Side spectral centre mask + sustained-background tracking.
 *
 * Short-drama dialogue sits in the centre while music is wide, sustained and bass-heavy, so
 * per STFT bin (1024-point FFT, 256 hop, periodic Hann) the mid channel gets a mask combining
 * centre dominance |M|²/(|M|²+|S|²) with a Wiener term against a slowly tracked background
 * spectrum (fast down, slow up, frozen upward in the speech band during loud dialogue so
 * voices are not absorbed into the background estimate). Frequency bands cut sub-120 Hz
 * rumble hardest, protect 300–3400 Hz, and roll off air/cymbal energy above 7 kHz; the side
 * channel is attenuated outright and centre dialogue gets a small lift. The existing
 * [PlaybackLoudnessProcessor] runs after this and peak-limits the result.
 *
 * Streaming overlap-add delays audio by [LATENCY_FRAMES] frames (16 ms at 48 kHz). The sink
 * wrapper adds [latencyUs] to the reported playback position so the video renderer holds
 * frames back by the same amount and lip-sync is preserved. When the tier is off the chain
 * is a bulk byte copy (zero per-sample work); toggling mid-playback crossfades over
 * [FADE_FRAMES] frames and ramps parameters so there is no click or timing jump.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class BackgroundDuckingProcessor(
    private val tierProvider: () -> BackgroundDuckingTier = { BackgroundDucking.tier },
) : BaseAudioProcessor() {

    /** Algorithmic delay currently in the chain; 0 while bypassed. Read by the sink wrapper. */
    @Volatile
    var latencyUs: Long = 0
        private set

    private enum class State { BYPASS, ACTIVE, FADING_IN, FADING_OUT }

    private var state = State.BYPASS
    private var fadePosition = 0
    private var params = BackgroundDuckingParams.IDENTITY

    // Input history (last FFT_SIZE frames per channel) and overlap-add accumulators.
    private val frameL = FloatArray(FFT_SIZE)
    private val frameR = FloatArray(FFT_SIZE)
    private val olaL = FloatArray(FFT_SIZE)
    private val olaR = FloatArray(FFT_SIZE)

    // Frames read from the decoder but not yet consumed into a hop.
    private var pendingL = FloatArray(0)
    private var pendingR = FloatArray(0)
    private var pendingHead = 0
    private var pendingCount = 0

    // Per-bin state, sized BINS.
    private val prevGain = FloatArray(BINS) { 1f }
    private val background = FloatArray(BINS)
    private val powerSmooth = FloatArray(BINS)
    private var backgroundReady = false

    // Per-bin band tables, rebuilt when the sample rate changes.
    private var bandRate = 0
    private val midFloorScale = FloatArray(BINS)
    private val sideScale = FloatArray(BINS)
    private val liftScale = FloatArray(BINS)
    private val alphaScale = FloatArray(BINS)
    private val wienerFloor = FloatArray(BINS)
    private val speechBand = BooleanArray(BINS)

    // FFT scratch.
    private val midRe = FloatArray(FFT_SIZE)
    private val midIm = FloatArray(FFT_SIZE)
    private val sideRe = FloatArray(FFT_SIZE)
    private val sideIm = FloatArray(FFT_SIZE)
    private val outRe = FloatArray(FFT_SIZE)
    private val outIm = FloatArray(FFT_SIZE)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        // OFF means the processor is not in the chain at all: returning NOT_SET makes
        // Media3 skip it entirely, so the off state is bit-identical to .14. Crossing
        // the OFF boundary rebuilds the player (see rememberVideoPlayback), which
        // reconfigures the sink with the new chain.
        if (tierProvider() != BackgroundDuckingTier.OFF &&
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.channelCount in 1..2 && inputAudioFormat.sampleRate > 0
        ) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush() {
        resetState()
        // Start in the mode the user picked so "off" is a pure copy from the first buffer
        // and "on" primes the overlap-add with silence instead of fading in late.
        if (tierProvider() != BackgroundDuckingTier.OFF && inputAudioFormat.channelCount == 2) {
            state = State.ACTIVE
            params = BackgroundDuckingParams.forTier(tierProvider())
        }
        updateLatency()
    }

    override fun onReset() {
        resetState()
        latencyUs = 0
    }

    private fun resetState() {
        failed = false
        watchdogInEnergy = 0.0; watchdogOutEnergy = 0.0; watchdogFrames = 0
        watchdogResets = 0; watchdogCooldownHops = 0; watchdogBypassed = false
        state = State.BYPASS
        fadePosition = 0
        params = BackgroundDuckingParams.IDENTITY
        frameL.fill(0f); frameR.fill(0f); olaL.fill(0f); olaR.fill(0f)
        pendingHead = 0; pendingCount = 0
        prevGain.fill(1f); background.fill(0f); powerSmooth.fill(0f)
        backgroundReady = false
    }

    private var diagCalls = 0
    private var diagOutEnergy = 0.0
    private var diagOutCount = 0L

    private var failed = false

    // .21 output watchdog: if input is clearly audible but output collapses for a
    // sustained window, the estimator has absorbed the programme itself. Reset it;
    // repeated collapses bypass ducking for the rest of the stream (direct audio
    // always beats silent audio). Cleared on flush/reset like other state.
    private var watchdogInEnergy = 0.0
    private var watchdogOutEnergy = 0.0
    private var watchdogFrames = 0
    private var watchdogResets = 0
    private var watchdogCooldownHops = 0
    private var watchdogBypassed = false

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (failed) {
            val output = replaceOutputBuffer(inputBuffer.remaining())
            output.put(inputBuffer)
            output.flip()
            return
        }
        try {
            queueInputInternal(inputBuffer)
        } catch (e: Exception) {
            // Never let a DSP fault kill the audio renderer: fall back to a plain copy
            // for the rest of this stream and say so in the log.
            failed = true
            state = State.BYPASS
            latencyUs = 0
            android.util.Log.e("HGDUCK", "processor failed, bypassing", e)
            val output = replaceOutputBuffer(inputBuffer.remaining())
            output.put(inputBuffer)
            output.flip()
        }
    }

    private fun queueInputInternal(inputBuffer: ByteBuffer) {
        val channels = inputAudioFormat.channelCount
        val tier = tierProvider()
        if (++diagCalls % 200 == 1) {
            val dup = inputBuffer.duplicate().order(inputBuffer.order()).asShortBuffer()
            var energy = 0.0
            var peak = 0
            while (dup.hasRemaining()) {
                val v = dup.get().toInt()
                energy += v.toDouble() * v
                if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
            }
            val rms = if (dup.capacity() > 0) kotlin.math.sqrt(energy / dup.capacity()) else 0.0
            android.util.Log.i(
                "HGDUCK",
                "call=$diagCalls tier=$tier state=$state ch=$channels rate=${inputAudioFormat.sampleRate} " +
                    "enc=${inputAudioFormat.encoding} order=${inputBuffer.order()} remaining=${inputBuffer.remaining()} " +
                    "inRms=${rms.toInt()} inPeak=$peak outRms=" +
                    (if (diagOutCount > 0) kotlin.math.sqrt(diagOutEnergy / diagOutCount).toInt() else -1),
            )
            diagOutEnergy = 0.0; diagOutCount = 0
        }
        if (channels != 2 || (watchdogBypassed && state == State.BYPASS) ||
            (tier == BackgroundDuckingTier.OFF && state == State.BYPASS)) {
            // Mono has no side channel to duck; off is a bulk copy with no per-sample work.
            val output = replaceOutputBuffer(inputBuffer.remaining())
            output.put(inputBuffer)
            output.flip()
            return
        }
        if (state == State.BYPASS) {
            // Toggled on mid-playback: prime with silence and crossfade from direct audio.
            resetState()
            state = State.FADING_IN
            fadePosition = 0
        }
        val frames = inputBuffer.remaining() / (2 * channels)
        ensurePendingCapacity(pendingCount + frames)
        var tail = pendingHead + pendingCount
        while (inputBuffer.hasRemaining()) {
            pendingL[tail] = inputBuffer.short.toFloat()
            pendingR[tail] = inputBuffer.short.toFloat()
            tail++
        }
        pendingCount += frames

        val target = BackgroundDuckingParams.forTier(tier)
        // Output: whole hops processed below, plus the pending tail if we finish fading out
        // to bypass inside this call (those frames continue the direct timeline).
        val output = replaceOutputBuffer((frames + FFT_SIZE) * 2 * channels)
        while (pendingCount >= HOP) {
            rampParams(target)
            processHop(output)
            if (state == State.FADING_OUT && fadePosition >= FADE_FRAMES) {
                state = State.BYPASS
                // Flush the not-yet-consumed direct frames so no audio is dropped or reordered.
                while (pendingCount > 0) {
                    output.putShort(clampSample(pendingL[pendingHead]))
                    output.putShort(clampSample(pendingR[pendingHead]))
                    pendingHead++; pendingCount--
                }
                pendingHead = 0
                break
            }
            if (state == State.FADING_IN && fadePosition >= FADE_FRAMES) state = State.ACTIVE
            if (tier == BackgroundDuckingTier.OFF && state == State.ACTIVE && paramsNearIdentity()) {
                state = State.FADING_OUT
                fadePosition = 0
            }
        }
        if (pendingHead > 0 && pendingCount > 0) {
            pendingL.copyInto(pendingL, 0, pendingHead, pendingHead + pendingCount)
            pendingR.copyInto(pendingR, 0, pendingHead, pendingHead + pendingCount)
        }
        pendingHead = 0
        output.flip()
        updateLatency()
    }

    override fun onQueueEndOfStream() {
        if (state != State.BYPASS && inputAudioFormat.channelCount == 2) {
            // Drain the overlap-add tail (LATENCY_FRAMES) with silence so the last words of
            // an episode are not clipped when the stream ends or switches gaplessly.
            ensurePendingCapacity(pendingCount + LATENCY_FRAMES)
            var tail = pendingHead + pendingCount
            repeat(LATENCY_FRAMES) { pendingL[tail] = 0f; pendingR[tail] = 0f; tail++ }
            pendingCount += LATENCY_FRAMES
            val output = replaceOutputBuffer((pendingCount + HOP) * 4)
            while (pendingCount >= HOP) processHop(output)
            pendingHead = 0; pendingCount = 0
            output.flip()
        }
    }

    private fun updateLatency() {
        val rate = inputAudioFormat.sampleRate
        latencyUs = if (state == State.BYPASS || rate <= 0) 0
        else LATENCY_FRAMES * 1_000_000L / rate
    }

    private fun paramsNearIdentity(): Boolean =
        params.sideGain > 0.99f && params.backgroundAlpha < 0.02f && params.midFloor > 0.99f

    private fun rampParams(target: BackgroundDuckingParams) {
        val k = 0.08f // ~65 ms time constant at a 256-frame hop / 48 kHz
        params = BackgroundDuckingParams(
            sideGain = params.sideGain + (target.sideGain - params.sideGain) * k,
            midFloor = params.midFloor + (target.midFloor - params.midFloor) * k,
            centerPower = params.centerPower + (target.centerPower - params.centerPower) * k,
            dialogueLift = params.dialogueLift + (target.dialogueLift - params.dialogueLift) * k,
            backgroundAlpha = params.backgroundAlpha +
                (target.backgroundAlpha - params.backgroundAlpha) * k,
        )
    }

    private fun ensurePendingCapacity(needed: Int) {
        if (pendingHead + needed <= pendingL.size) return
        if (needed <= pendingL.size) {
            pendingL.copyInto(pendingL, 0, pendingHead, pendingHead + pendingCount)
            pendingR.copyInto(pendingR, 0, pendingHead, pendingHead + pendingCount)
            pendingHead = 0
            return
        }
        val capacity = maxOf(needed, pendingL.size * 2, FFT_SIZE)
        val nextL = FloatArray(capacity)
        val nextR = FloatArray(capacity)
        pendingL.copyInto(nextL, 0, pendingHead, pendingHead + pendingCount)
        pendingR.copyInto(nextR, 0, pendingHead, pendingHead + pendingCount)
        pendingL = nextL; pendingR = nextR; pendingHead = 0
    }

    /** Consumes one hop from pending, emits HOP frames into [output]. */
    private fun processHop(output: ByteBuffer) {
        // Shift history and append the new hop; frame[FFT_SIZE-HOP..] is the direct audio
        // used for toggle crossfades, frame[0..HOP] is the timeline being emitted.
        frameL.copyInto(frameL, 0, HOP, FFT_SIZE)
        frameR.copyInto(frameR, 0, HOP, FFT_SIZE)
        pendingL.copyInto(frameL, FFT_SIZE - HOP, pendingHead, pendingHead + HOP)
        pendingR.copyInto(frameR, FFT_SIZE - HOP, pendingHead, pendingHead + HOP)
        pendingHead += HOP; pendingCount -= HOP

        ensureBandTables(inputAudioFormat.sampleRate)
        for (i in 0 until FFT_SIZE) {
            val window = WINDOW[i]
            midRe[i] = (frameL[i] + frameR[i]) * 0.5f * window
            midIm[i] = 0f
            sideRe[i] = (frameL[i] - frameR[i]) * 0.5f * window
            sideIm[i] = 0f
        }
        fft(midRe, midIm, inverse = false)
        fft(sideRe, sideIm, inverse = false)

        val p = params
        for (bin in 0 until BINS) {
            val midPower = midRe[bin] * midRe[bin] + midIm[bin] * midIm[bin]
            val sidePower = sideRe[bin] * sideRe[bin] + sideIm[bin] * sideIm[bin]
            powerSmooth[bin] = if (!backgroundReady) midPower
            else 0.6f * powerSmooth[bin] + 0.4f * midPower
            if (!backgroundReady) {
                background[bin] = powerSmooth[bin]
            } else if (powerSmooth[bin] < background[bin]) {
                background[bin] += 0.05f * (powerSmooth[bin] - background[bin])
            } else {
                // .17: the speech-band freeze used to block upward tracking entirely
                // whenever power exceeded 4x the estimate. The estimate starts near
                // silence (first frame is mostly zero padding), so sustained music in
                // the 300-3400 Hz band never got learned, the Wiener term stayed near
                // 1 and weak/strong both capped out around -4.5 dB in pauses -- the
                // user reported switching tiers made no audible difference. Frozen
                // bins now still leak upward at 30% rate: dialogue bursts (short,
                // sparse) barely move the estimate, sustained BGM is learned within
                // a second or two and actually gets ducked.
                val frozen = speechBand[bin] &&
                    powerSmooth[bin] > 4f * maxOf(background[bin], 1e-12f)
                background[bin] += (if (frozen) 0.003f else 0.01f) *
                    (powerSmooth[bin] - background[bin])
            }
            // .21: cap the estimate relative to current power and decay it slowly
            // toward zero, so a loud passage cannot leave background >> power and
            // pin the Wiener term at 0 through the quiet dialogue that follows.
            // The per-band Wiener floor is the hard guarantee: speech bins can
            // never be masked below 0.35 however long the programme sustains.
            if (!background[bin].isFinite() || !powerSmooth[bin].isFinite()) {
                background[bin] = 0f; powerSmooth[bin] = midPower; prevGain[bin] = 1f
            }
            background[bin] = minOf(background[bin] * 0.99995f, powerSmooth[bin] * 0.95f)
            val floor = (p.midFloor * midFloorScale[bin]).coerceIn(0.03f, 1f)
            val wiener = (1f - p.backgroundAlpha * alphaScale[bin] * background[bin] /
                (powerSmooth[bin] + 1e-12f)).coerceIn(wienerFloor[bin], 1f)
            val centre = midPower / (midPower + sidePower + 1e-12f)
            val centreMask = floor + (1f - floor) * centre.pow(p.centerPower)
            val target = maxOf(floor, minOf(centreMask, floor + (1f - floor) * wiener))
            val gain = if (target < prevGain[bin]) {
                prevGain[bin] * 0.5f + target * 0.5f
            } else {
                prevGain[bin] * 0.82f + target * 0.18f
            }
            prevGain[bin] = gain
            val midGain = gain * (1f + (p.dialogueLift - 1f) * liftScale[bin])
            val sideGain = p.sideGain * sideScale[bin]
            applyBin(bin, midGain, sideGain)
            if (bin in 1 until FFT_SIZE / 2) applyBin(FFT_SIZE - bin, midGain, sideGain)
        }
        backgroundReady = true

        // Inverse transform L = M + S and R = M - S (packed in outRe/outIm per channel).
        inverseChannel(sign = 1f, ola = olaL)
        inverseChannel(sign = -1f, ola = olaR)

        for (i in 0 until HOP) {
            var left = olaL[i] / WOLA_NORM
            var right = olaR[i] / WOLA_NORM
            when (state) {
                State.FADING_IN -> {
                    val mix = (fadePosition + i).toFloat() / FADE_FRAMES
                    left = frameL[FFT_SIZE - HOP + i] * (1f - mix) + left * mix
                    right = frameR[FFT_SIZE - HOP + i] * (1f - mix) + right * mix
                }
                State.FADING_OUT -> {
                    val mix = (fadePosition + i).toFloat() / FADE_FRAMES
                    left = left * (1f - mix) + frameL[FFT_SIZE - HOP + i] * mix
                    right = right * (1f - mix) + frameR[FFT_SIZE - HOP + i] * mix
                }
                else -> Unit
            }
            output.putShort(clampSample(left))
            output.putShort(clampSample(right))
            diagOutEnergy += left * left + right * right
            diagOutCount += 2
            val inL = frameL[i]; val inR = frameR[i]
            watchdogInEnergy += inL * inL + inR * inR
            watchdogOutEnergy += left * left + right * right
        }
        watchdogFrames += HOP
        if (watchdogCooldownHops > 0) watchdogCooldownHops--
        if (watchdogFrames >= WATCHDOG_WINDOW_FRAMES) {
            val inRms = kotlin.math.sqrt(watchdogInEnergy / (2.0 * watchdogFrames))
            val ratio = watchdogOutEnergy / maxOf(watchdogInEnergy, 1.0)
            if (state == State.ACTIVE && watchdogCooldownHops == 0 &&
                inRms > 800.0 && ratio < 0.04) {
                watchdogResets++
                android.util.Log.w(
                    "HGDUCK",
                    "watchdog collapse inRms=${inRms.toInt()} ratio=$ratio resets=$watchdogResets",
                )
                if (watchdogResets >= 3) {
                    // Give up ducking for this stream; fade to direct audio.
                    watchdogBypassed = true
                    state = State.FADING_OUT
                    fadePosition = 0
                } else {
                    background.fill(0f); powerSmooth.fill(0f)
                    prevGain.fill(1f); backgroundReady = false
                }
                watchdogCooldownHops = WATCHDOG_COOLDOWN_HOPS
            }
            watchdogInEnergy = 0.0; watchdogOutEnergy = 0.0; watchdogFrames = 0
        }
        if (state == State.FADING_IN || state == State.FADING_OUT) fadePosition += HOP
        olaL.copyInto(olaL, 0, HOP, FFT_SIZE)
        olaR.copyInto(olaR, 0, HOP, FFT_SIZE)
        olaL.fill(0f, FFT_SIZE - HOP, FFT_SIZE)
        olaR.fill(0f, FFT_SIZE - HOP, FFT_SIZE)
    }

    /** Writes masked M/S spectra for one bin into the packed inverse-FFT inputs. */
    private fun applyBin(bin: Int, midGain: Float, sideGain: Float) {
        // Store masked mid in midRe/midIm and masked side in sideRe/sideIm in place; the
        // inverse step combines them. Bins above Nyquist mirror the same real gains.
        midRe[bin] *= midGain; midIm[bin] *= midGain
        sideRe[bin] *= sideGain; sideIm[bin] *= sideGain
    }

    private fun inverseChannel(sign: Float, ola: FloatArray) {
        for (i in 0 until FFT_SIZE) {
            outRe[i] = midRe[i] + sign * sideRe[i]
            outIm[i] = midIm[i] + sign * sideIm[i]
        }
        fft(outRe, outIm, inverse = true)
        for (i in 0 until FFT_SIZE) ola[i] += outRe[i] * WINDOW[i]
    }

    private fun clampSample(value: Float): Short =
        if (value.isFinite()) value.roundToInt().coerceIn(-32_768, 32_767).toShort() else 0

    private fun ensureBandTables(sampleRate: Int) {
        if (bandRate == sampleRate) return
        bandRate = sampleRate
        for (bin in 0 until BINS) {
            val freq = bin.toFloat() * sampleRate / FFT_SIZE
            val (floorScale, side, lift) = when {
                freq < 120f -> Triple(0.25f, 0.4f, 0f)
                freq < 250f -> Triple(0.55f, 0.7f, 0.3f)
                freq < 3_400f -> Triple(1f, 1f, 1f)
                freq < 7_000f -> Triple(0.8f, 0.8f, 0.4f)
                else -> Triple(0.5f, 0.5f, 0f)
            }
            midFloorScale[bin] = floorScale
            sideScale[bin] = side
            liftScale[bin] = lift
            speechBand[bin] = freq in 300f..3_400f
            alphaScale[bin] = when {
                speechBand[bin] -> 0.7f
                freq < 250f -> 1.3f
                else -> 1f
            }
            // .21 Wiener floors: speech protected hardest, bass/air can duck deep.
            wienerFloor[bin] = when {
                speechBand[bin] -> 0.35f
                freq < 250f -> 0.05f
                freq < 7_000f -> 0.15f
                else -> 0.08f
            }
        }
    }

    /** Iterative radix-2 FFT; inverse includes the 1/N scaling. */
    private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        var j = 0
        for (i in 1 until FFT_SIZE) {
            var bit = FFT_SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }
        var length = 2
        while (length <= FFT_SIZE) {
            val angle = (if (inverse) 2.0 else -2.0) * PI / length
            val stepRe = cos(angle).toFloat()
            val stepIm = sin(angle).toFloat()
            var base = 0
            while (base < FFT_SIZE) {
                var twiddleRe = 1f
                var twiddleIm = 0f
                for (k in 0 until length / 2) {
                    val even = base + k
                    val odd = even + length / 2
                    val oddRe = re[odd] * twiddleRe - im[odd] * twiddleIm
                    val oddIm = re[odd] * twiddleIm + im[odd] * twiddleRe
                    re[odd] = re[even] - oddRe
                    im[odd] = im[even] - oddIm
                    re[even] += oddRe
                    im[even] += oddIm
                    val nextRe = twiddleRe * stepRe - twiddleIm * stepIm
                    twiddleIm = twiddleRe * stepIm + twiddleIm * stepRe
                    twiddleRe = nextRe
                }
                base += length
            }
            length = length shl 1
        }
        if (inverse) {
            val scale = 1f / FFT_SIZE
            for (i in 0 until FFT_SIZE) {
                re[i] *= scale
                im[i] *= scale
            }
        }
    }

    private companion object {
        const val FFT_SIZE = 1024
        const val HOP = 256
        const val BINS = FFT_SIZE / 2 + 1
        const val LATENCY_FRAMES = FFT_SIZE - HOP // 768 frames = 16 ms at 48 kHz
        const val FADE_FRAMES = 512
        /** ~2 s at 48 kHz; collapse = output under -14 dB of audible input. */
        const val WATCHDOG_WINDOW_FRAMES = 96_000
        const val WATCHDOG_COOLDOWN_HOPS = 1_875 // ~10 s
        /** Sum of squared periodic-Hann windows at hop FFT_SIZE/4. */
        const val WOLA_NORM = 1.5f
        val WINDOW = FloatArray(FFT_SIZE) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / FFT_SIZE)).toFloat()
        }
    }
}

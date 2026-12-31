// SPDX-License-Identifier: GPL-3.0-only
package com.hongguo.android

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class BackgroundDuckingProcessorTest {
    private var tier = BackgroundDuckingTier.OFF

    private fun processor(rate: Int = 48_000, channels: Int = 2) =
        BackgroundDuckingProcessor { tier }.apply {
            val format = AudioFormat(rate, channels, C.ENCODING_PCM_16BIT)
            assertEquals(format, configure(format))
            flush()
            assertTrue(isActive)
        }

    /** Feeds interleaved samples in [chunkFrames] pieces and collects every output sample. */
    private fun BackgroundDuckingProcessor.process(
        samples: ShortArray,
        channels: Int = 2,
        chunkFrames: Int = Int.MAX_VALUE,
    ): ShortArray {
        val collected = ArrayList<Short>(samples.size + 4096)
        var frame = 0
        val totalFrames = samples.size / channels
        while (frame < totalFrames) {
            val count = minOf(chunkFrames, totalFrames - frame)
            val input = ByteBuffer.allocateDirect(count * channels * 2)
                .order(ByteOrder.nativeOrder())
            input.asShortBuffer().put(samples, frame * channels, count * channels)
            queueInput(input)
            assertFalse(input.hasRemaining())
            val result = output.asShortBuffer()
            while (result.hasRemaining()) collected.add(result.get())
            frame += count
        }
        return ShortArray(collected.size) { collected[it] }
    }

    private fun BackgroundDuckingProcessor.drain(): ShortArray {
        queueEndOfStream()
        val result = output.asShortBuffer()
        val collected = ShortArray(result.remaining())
        result.get(collected)
        assertTrue(isEnded)
        return collected
    }

    /** Stereo music bed: wide pad chords, centre bass, alternating wide arpeggio. */
    private fun musicBed(rate: Int = 48_000, seconds: Int = 6): ShortArray {
        val frames = rate * seconds
        val samples = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            var left = 0.16 * sin(2 * PI * 55 * t) + 0.10 * sin(2 * PI * 110 * t)
            var right = left
            for ((index, freq) in listOf(220.0, 261.6, 329.6, 392.0).withIndex()) {
                left += 0.10 * sin(2 * PI * freq * t + index)
                right += 0.10 * sin(2 * PI * freq * 1.003 * t - index)
            }
            if (sin(2 * PI * 2 * t) > 0) left += 0.06 * sin(2 * PI * 880 * t)
            else right += 0.06 * sin(2 * PI * 1174 * t)
            samples[2 * i] = (left * 20_000).roundToInt().toShort()
            samples[2 * i + 1] = (right * 20_000).roundToInt().toShort()
        }
        return samples
    }

    private fun rmsDb(samples: ShortArray, fromFrame: Int): Double {
        var sum = 0.0
        var count = 0
        for (i in fromFrame * 2 until samples.size) {
            sum += samples[i].toDouble() * samples[i]
            count++
        }
        return 10 * log10(sum / count)
    }

    @Test fun offIsNotInChainAtAll() {
        // .16: OFF returns NOT_SET from configure so Media3 skips the processor
        // entirely; the audio path is bit-identical to having no ducking processor.
        tier = BackgroundDuckingTier.OFF
        val p = BackgroundDuckingProcessor { tier }
        val format = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(AudioFormat.NOT_SET, p.configure(format))
        p.flush()
        assertFalse(p.isActive)
        assertEquals(0L, p.latencyUs)
    }

    @Test fun weakAndStrongSuppressMusicBed() {
        val input = musicBed()
        val inputDb = rmsDb(input, 48_000 * 2)
        val suppression = mutableMapOf<BackgroundDuckingTier, Double>()
        for (candidate in listOf(BackgroundDuckingTier.WEAK, BackgroundDuckingTier.STRONG)) {
            tier = candidate
            val p = processor()
            val output = p.process(input) + p.drain()
            // Stream is input plus the 768-frame EOS tail drain (1536 interleaved samples);
            // the sink position offset keeps the media timeline aligned.
            assertEquals(input.size + 1536, output.size)
            assertEquals(16_000L, p.latencyUs)
            suppression[candidate] = inputDb - rmsDb(output, 48_000 * 2)
        }
        // .17 tracker fix: sustained BGM is learned, so tiers separate clearly.
        assertTrue("weak ${suppression[BackgroundDuckingTier.WEAK]}",
            suppression.getValue(BackgroundDuckingTier.WEAK) > 4.0)
        assertTrue("strong ${suppression[BackgroundDuckingTier.STRONG]}",
            suppression.getValue(BackgroundDuckingTier.STRONG) > 7.0)
        assertTrue(suppression.getValue(BackgroundDuckingTier.STRONG) >
            suppression.getValue(BackgroundDuckingTier.WEAK) + 2.0)
    }

    @Test fun centredMusicInSpeechBandIsLearnedAndDucked() {
        // Regression for .16 "调节没有反应": identical channels (centred BGM, the
        // common short-drama mix) with energy in the 250-500 Hz speech band. The old
        // speech-band freeze locked the background estimate near silence, so both
        // tiers capped around -4.5 dB and switching tiers was inaudible.
        val rate = 48_000
        val frames = rate * 6
        val input = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            var value = 0.16 * sin(2 * PI * 55 * t) + 0.10 * sin(2 * PI * 110 * t)
            for (freq in listOf(220.0, 261.6, 329.6, 392.0)) {
                value += 0.10 * sin(2 * PI * freq * t)
            }
            val sample = (value * 20_000).roundToInt().toShort()
            input[2 * i] = sample
            input[2 * i + 1] = sample
        }
        val inputDb = rmsDb(input, rate * 3)
        val suppression = mutableMapOf<BackgroundDuckingTier, Double>()
        for (candidate in listOf(BackgroundDuckingTier.WEAK, BackgroundDuckingTier.STRONG)) {
            tier = candidate
            val output = processor().let { it.process(input) + it.drain() }
            suppression[candidate] = inputDb - rmsDb(output, rate * 3)
        }
        // .21: per-band Wiener floor (speech 0.35) + strong floor 0.38 cap the
        // deepest suppression so sustained dialogue+music can never collapse to
        // silence; strong measured ~7.2 dB here (was >8 before the floor).
        assertTrue("weak ${suppression[BackgroundDuckingTier.WEAK]} strong ${suppression[BackgroundDuckingTier.STRONG]}",
            suppression.getValue(BackgroundDuckingTier.WEAK) > 4.0)
        assertTrue("weak ${suppression[BackgroundDuckingTier.WEAK]} strong ${suppression[BackgroundDuckingTier.STRONG]}",
            suppression.getValue(BackgroundDuckingTier.STRONG) > 7.0)
        println("centred suppression weak=${suppression[BackgroundDuckingTier.WEAK]} strong=${suppression[BackgroundDuckingTier.STRONG]}")
        // Tier gap narrows with the floor (measured weak ~5.35, strong ~7.21).
        assertTrue(suppression.getValue(BackgroundDuckingTier.STRONG) >
            suppression.getValue(BackgroundDuckingTier.WEAK) + 1.5)
    }

    @Test fun centreDialogueSurvivesOverMusicBed() {
        val rate = 48_000
        val bed = musicBed()
        val dialogue = DoubleArray(rate * 6)
        val random = kotlin.random.Random(3)
        var pos = 0
        while (pos < dialogue.size) {
            if (random.nextFloat() < 0.75f) {
                val length = (rate * random.nextDouble(0.09, 0.22)).toInt()
                val f0 = random.nextDouble(95.0, 210.0)
                val formant = random.nextDouble(500.0, 1800.0)
                for (n in 0 until length) {
                    if (pos + n >= dialogue.size) break
                    var value = 0.0
                    for (harmonic in 1..23) {
                        val freq = harmonic * f0
                        val amp = kotlin.math.exp(-((freq - formant) * (freq - formant)) /
                            (2 * 450.0 * 450.0)) * 0.5 + 0.25 / harmonic
                        value += amp * sin(2 * PI * freq * n / rate + harmonic)
                    }
                    val envelope = sin(PI * n / length)
                    dialogue[pos + n] = value * sqrt(envelope) * 0.16 * 20_000
                }
                pos += length + (rate * random.nextDouble(0.03, 0.12)).toInt()
            } else {
                pos += (rate * random.nextDouble(0.3, 0.7)).toInt()
            }
        }
        val mixed = ShortArray(bed.size) { index ->
            (bed[index] + dialogue[index / 2]).roundToInt().coerceIn(-32_768, 32_767).toShort()
        }
        for (candidate in listOf(BackgroundDuckingTier.WEAK, BackgroundDuckingTier.STRONG)) {
            tier = candidate
            val output = processor().let { it.process(mixed) + it.drain() }
            // Project the output mid channel onto the known dialogue after adaptation,
            // accounting for the 768-frame delay.
            var dot = 0.0
            var energy = 0.0
            for (frame in rate * 2 until rate * 6 - 768) {
                val mid = (output[2 * (frame + 768)] + output[2 * (frame + 768) + 1]) / 2.0
                if (kotlin.math.abs(dialogue[frame]) > 400) {
                    dot += mid * dialogue[frame]
                    energy += dialogue[frame] * dialogue[frame]
                }
            }
            val gainDb = 20 * log10(dot / energy)
            assertTrue("$candidate dialogue gain $gainDb dB", gainDb in -2.0..2.0)
        }
    }

    @Test fun strongTierDoesNotCollapseOverLongSustainedProgramme() {
        // .21 regression: AI/strong played a while then went silent. Sustained
        // centred dialogue + music with no gaps lets the background estimate catch
        // up with the programme; effective speech alpha > 1 pinned the Wiener term
        // at 0 and every bin sat on its floor (speech about -8 dB, bass -22 dB).
        // Run a full minute and require the last 10 s to stay clearly audible in
        // both tiers, with strong still ducking more than weak.
        val rate = 48_000
        val seconds = 60
        val input = ShortArray(rate * seconds * 2)
        for (i in 0 until rate * seconds) {
            val t = i.toDouble() / rate
            // Continuous voiced dialogue: harmonic stack, slowly wandering pitch.
            val f0 = 140.0 + 40.0 * sin(2 * PI * 0.23 * t)
            var dialogue = 0.0
            for (harmonic in 1..16) {
                dialogue += sin(2 * PI * harmonic * f0 * t + harmonic) / harmonic
            }
            dialogue *= 0.16 * (0.75 + 0.25 * sin(2 * PI * 2.7 * t))
            var music = 0.14 * sin(2 * PI * 55 * t) + 0.08 * sin(2 * PI * 110 * t)
            for (freq in listOf(220.0, 261.6, 329.6, 392.0)) {
                music += 0.07 * sin(2 * PI * freq * t)
            }
            val sample = ((dialogue + music) * 20_000).roundToInt()
                .coerceIn(-32_768, 32_767).toShort()
            input[2 * i] = sample
            input[2 * i + 1] = sample
        }
        val inputDb = rmsDb(input, rate * (seconds - 10))
        val tailDb = mutableMapOf<BackgroundDuckingTier, Double>()
        for (candidate in listOf(BackgroundDuckingTier.WEAK, BackgroundDuckingTier.STRONG)) {
            tier = candidate
            val output = processor().let {
                it.process(input, chunkFrames = 4096) + it.drain()
            }
            tailDb[candidate] = rmsDb(output, rate * (seconds - 10)) - inputDb
        }
        println("long tail weak=${tailDb[BackgroundDuckingTier.WEAK]} dB strong=${tailDb[BackgroundDuckingTier.STRONG]} dB")
        assertTrue("weak tail ${tailDb[BackgroundDuckingTier.WEAK]} dB",
            tailDb.getValue(BackgroundDuckingTier.WEAK) > -5.0)
        assertTrue("strong tail ${tailDb[BackgroundDuckingTier.STRONG]} dB",
            tailDb.getValue(BackgroundDuckingTier.STRONG) > -7.0)
    }

    @Test fun splittingBuffersDoesNotChangeSamples() {
        tier = BackgroundDuckingTier.STRONG
        val input = musicBed(seconds = 3)
        val expected = processor().let { it.process(input) + it.drain() }
        val split = processor().let { it.process(input, chunkFrames = 379) + it.drain() }
        assertArrayEquals(expected, split)
    }

    @Test fun togglingOffMidPlaybackReturnsToBypass() {
        tier = BackgroundDuckingTier.STRONG
        val p = processor()
        val input = musicBed(seconds = 2)
        p.process(input.copyOfRange(0, 48_000), chunkFrames = 4096)
        assertEquals(16_000L, p.latencyUs)
        tier = BackgroundDuckingTier.OFF
        // Parameter ramp + crossfade finish well within two seconds of audio.
        val tail = p.process(input, chunkFrames = 4096)
        assertEquals(0L, p.latencyUs)
        // Once bypassed, output is the exact input again.
        assertArrayEquals(input, p.process(input, chunkFrames = 4096))
        assertTrue(tail.isNotEmpty())
    }

    @Test fun togglingOnMidPlaybackEngagesWithoutDroppingAudio() {
        // .16: a player created while OFF has no processor in the chain at all and
        // crossing OFF rebuilds it; within one chain, OFF->WEAK re-engages cleanly.
        tier = BackgroundDuckingTier.WEAK
        val p = processor()
        val input = musicBed(seconds = 2)
        tier = BackgroundDuckingTier.OFF
        p.process(input, chunkFrames = 4096) // ramp down to bypass
        assertEquals(0L, p.latencyUs)
        assertArrayEquals(input.copyOfRange(0, 48_000),
            p.process(input.copyOfRange(0, 48_000), chunkFrames = 4096))
        tier = BackgroundDuckingTier.WEAK
        val output = p.process(input, chunkFrames = 4096) + p.drain()
        assertEquals(16_000L, p.latencyUs)
        // Only the 768-frame EOS tail is extra; no audio is dropped on toggle.
        assertEquals(input.size + 1536, output.size)
    }

    @Test fun monoPassesThroughAndOtherFormatsAreBypassed() {
        tier = BackgroundDuckingTier.STRONG
        val mono = ShortArray(48_000) { (8_000 * sin(2 * PI * 440 * it / 48_000)).roundToInt().toShort() }
        val p = processor(channels = 1)
        assertArrayEquals(mono, p.process(mono, channels = 1, chunkFrames = 1000))
        assertEquals(0L, p.latencyUs)
        for (format in listOf(
            AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT),
            AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT),
            AudioFormat(48_000, 2, C.ENCODING_AC3),
        )) {
            assertEquals(AudioFormat.NOT_SET, p.configure(format))
            p.flush()
            assertFalse(p.isActive)
        }
    }

    @Test fun autoResolutionFollowsDeviceClassAndAiDegradesHonestly() {
        fun resolve(mode: BackgroundDuckingMode, big: Boolean, high: Boolean, ai: Boolean = false) =
            resolveBackgroundDucking(mode, big, high, ai)
        assertEquals(BackgroundDuckingTier.OFF,
            resolve(BackgroundDuckingMode.OFF, big = false, high = true).tier)
        // TV / car / low-performance auto -> weak DSP.
        assertEquals(BackgroundDuckingTier.WEAK,
            resolve(BackgroundDuckingMode.AUTO, big = true, high = true).tier)
        assertEquals(BackgroundDuckingTier.WEAK,
            resolve(BackgroundDuckingMode.AUTO, big = false, high = false).tier)
        // .16: auto is WEAK on every device class (the .15 strong-auto phone went
        // effectively silent for the user); explicit AI still degrades to strong DSP.
        assertEquals(BackgroundDuckingTier.WEAK,
            resolve(BackgroundDuckingMode.AUTO, big = false, high = true, ai = true).tier)
        val auto = resolve(BackgroundDuckingMode.AUTO, big = false, high = true)
        assertEquals(BackgroundDuckingTier.WEAK, auto.tier)
        assertFalse(auto.aiDegraded)
        val explicitAi = resolve(BackgroundDuckingMode.AI, big = true, high = false)
        assertEquals(BackgroundDuckingTier.STRONG, explicitAi.tier)
        assertTrue(explicitAi.aiDegraded)
        // Explicit tiers are honoured on every form factor.
        assertEquals(BackgroundDuckingTier.STRONG,
            resolve(BackgroundDuckingMode.STRONG, big = true, high = false).tier)
        assertEquals(BackgroundDuckingTier.WEAK,
            resolve(BackgroundDuckingMode.WEAK, big = false, high = true).tier)
        assertEquals(BackgroundDuckingMode.AUTO, BackgroundDuckingMode.fromKey(null))
        assertEquals(BackgroundDuckingMode.AUTO, BackgroundDuckingMode.fromKey("bogus"))
    }
}

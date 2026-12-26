package app.tuyasync.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class WhiteMusic(
    val mode: MusicMode = MusicMode.MELODY,
    val minimum: Int = 50,
    val maximum: Int = 1000,
    val temperature: Int = 400,
    val bass: Int = 100,
    val melodyGain: Int = 100,
    val decayMs: Int = 200,
) {
    fun withMinimum(fraction: Float) = copy(minimum = level(fraction).coerceIn(10, maximum))
    fun withMaximum(fraction: Float) = copy(maximum = level(fraction).coerceIn(minimum, 1000))

    private fun level(fraction: Float) = (fraction * 100).roundToInt() * 10
}

data class SpectrumFrame(val bars: List<Float>, val brightness: Int)

class MusicSpectrum {
    companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_MS = 40
        const val SAMPLES = SAMPLE_RATE * FRAME_MS / 1000
        const val BARS = 48
        private const val SIZE = 2048
        private const val BIN_HZ = SAMPLE_RATE.toDouble() / SIZE
    }

    private val fft = RealFFT(SIZE)
    private val window = DoubleArray(SAMPLES) {
        (0.5 - 0.5 * cos(2 * PI * it / (SAMPLES - 1))) * sqrt(2.0 / (SIZE * SAMPLES * 0.375)) / 32768
    }
    private val powers = DoubleArray(SIZE / 2)
    private val edges = IntArray(BARS + 1).apply {
        for (i in indices) {
            val logBin = 7 * (16_000 / (7 * BIN_HZ)).pow((i - 6.0) / (BARS - 6))
            this[i] = if (i <= 6) i + 1 else maxOf(this[i - 1] + 1, logBin.roundToInt())
        }
    }
    private val barLevels = FloatArray(BARS)
    private var peak = 0.0
    private var bassAverage = 0.0
    private var midLevel = 0.0
    private var highLevel = 0.0
    private var envelope = 0.0
    private var lastBrightness: Int? = null
    private var mode: MusicMode? = null
    private var note = 0

    fun process(samples: ShortArray, settings: WhiteMusic): SpectrumFrame {
        require(samples.size == SAMPLES)
        if (settings.mode != mode) {
            mode = settings.mode
            peak = 0.0
            bassAverage = 0.0
            midLevel = 0.0
            highLevel = 0.0
            envelope = 0.0
            note = 0
            lastBrightness = null
        }
        val mean = samples.average()
        for (i in samples.indices) fft.input[i] = (samples[i] - mean) * window[i]
        fft.transform()
        var bass = 0.0
        var mids = 0.0
        var highs = 0.0
        val bars = List(BARS) { bar ->
            var power = 0.0
            for (bin in edges[bar] until edges[bar + 1]) {
                val energy = fft.power(bin)
                powers[bin] = energy
                power += energy
                when {
                    bin * BIN_HZ <= 150 -> bass += energy
                    bin * BIN_HZ < 4000 -> mids += energy
                    else -> highs += energy
                }
            }
            val db = 10 * log10(power.coerceAtLeast(1e-8))
            val height = ((db + 66) / 60).coerceIn(0.0, 1.0).toFloat()
            barLevels[bar] = maxOf(height, barLevels[bar] - 0.12f)
            barLevels[bar]
        }

        val target = when (settings.mode) {
            MusicMode.BEAT -> beat(sqrt(bass), sqrt(mids), sqrt(highs), settings.bass)
            MusicMode.MELODY -> melody(mids) * settings.melodyGain / 100.0
        }
        return SpectrumFrame(bars, brightness(target.coerceIn(0.0, 1.1), settings))
    }

    private fun melody(midPower: Double): Double {
        var strongest = 0.0
        var candidate = 0
        for (bin in 8..68) {
            if (powers[bin] < powers[bin - 1] || powers[bin] < powers[bin + 1]) continue
            val fundamental = powers[bin] + powers[bin - 1] + powers[bin + 1]
            val harmonics = powers[bin * 2] + powers[bin * 3] * 0.5
            val continuity = if (abs(bin - note) <= 1) 1.25 else 1.0
            val score = (fundamental + minOf(fundamental, harmonics)) * continuity
            if (score > strongest) {
                strongest = score
                candidate = bin
            }
        }
        note = candidate
        val strength = sqrt(strongest)
        peak = maxOf(0.035, peak * 0.993, strength)
        if (note == 0 || strongest < midPower * 0.12) return 0.0
        val pitch = (log2(note * BIN_HZ / 180) / 3).coerceIn(0.0, 1.0)
        return (strength / peak).pow(0.65) * (0.53 + pitch * 0.47)
    }

    private fun beat(bass: Double, mids: Double, highs: Double, gain: Int): Double {
        midLevel += (mids - midLevel) * 0.24
        highLevel += (highs - highLevel) * 0.14
        val energy = sqrt(bass * bass + mids * mids + highLevel * highLevel)
        peak = maxOf(0.065, peak * 0.996, energy)

        val onset = (bass - bassAverage - 0.12 * peak).coerceAtLeast(0.0)
        bassAverage += (bass - bassAverage) * 0.18
        val kick = (0.36 * bass + 0.72 * onset) * gain / 100.0
        return (kick + 0.56 * midLevel + 0.12 * highLevel) / peak
    }

    private fun brightness(target: Double, settings: WhiteMusic): Int {
        val response = if (target > envelope) 0.64 else 1 - 0.1.pow(FRAME_MS * 0.5 / settings.decayMs)
        envelope = (envelope + (target - envelope) * response).coerceAtMost(1.0)

        val range = settings.maximum - settings.minimum
        val level = envelope * envelope
        val next = settings.minimum + (range * level).roundToInt()
        val previous = lastBrightness
        val threshold = maxOf(2, (range * 0.012).roundToInt())
        val output = when {
            level < 0.003 -> settings.minimum
            level >= 1.0 -> settings.maximum
            previous != null && previous in settings.minimum..settings.maximum && abs(previous - next) < threshold -> previous
            else -> next
        }
        lastBrightness = output
        return output
    }
}

private class RealFFT(private val size: Int) {
    init {
        require(size >= 2 && size.countOneBits() == 1)
    }

    val input = DoubleArray(size)
    private val real = DoubleArray(size)
    private val imag = DoubleArray(size)
    private val reversed = IntArray(size) { Integer.reverse(it) ushr (32 - size.countTrailingZeroBits()) }
    private val cosine = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sine = DoubleArray(size / 2) { -sin(2 * PI * it / size) }

    fun power(bin: Int) = real[bin] * real[bin] + imag[bin] * imag[bin]

    fun transform() {
        imag.fill(0.0)
        for (i in reversed.indices) real[reversed[i]] = input[i]
        var half = 1
        while (half < size) {
            val step = size / (2 * half)
            for (start in 0 until size step 2 * half) {
                for (i in start until start + half) {
                    val j = i + half
                    val k = (i - start) * step
                    val re = real[j] * cosine[k] - imag[j] * sine[k]
                    val im = real[j] * sine[k] + imag[j] * cosine[k]
                    real[j] = real[i] - re
                    imag[j] = imag[i] - im
                    real[i] += re
                    imag[i] += im
                }
            }
            half *= 2
        }
    }
}

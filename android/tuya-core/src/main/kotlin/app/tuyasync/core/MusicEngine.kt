package app.tuyasync.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The phone's music mode follows one of these signals. */
enum class MusicMode(val label: String) { BEAT("Beat"), MELODY("Melody") }

/** What one audio frame turns into: the colour to show at full strength, its level 0..1, and whether it was a beat. */
data class MusicFrame(val r: Int, val g: Int, val b: Int, val level: Double, val beat: Boolean, val energy: Double)

/**
 * Turns microphone audio into light: an adaptive loudness envelope drives brightness, and each beat steps to the next
 * palette colour. Pure Kotlin so it can be tested without a phone.
 */
class MusicEngine(var palette: List<Triple<Int, Int, Int>>) {
    var minLevel = 0.12
    var maxLevel = 1.0

    private var average = 0.0
    private var peak = 1e-4
    private var envelope = 0.0
    private var index = 0
    private var lastBeatMs = 0L

    fun process(samples: ShortArray, count: Int, nowMs: Long): MusicFrame {
        var sum = 0.0
        for (i in 0 until count) {
            val v = samples[i] / 32768.0
            sum += v * v
        }
        val rms = if (count > 0) sqrt(sum / count) else 0.0
        // Adaptive normalisation: the loudest recent level maps to full brightness.
        peak = max(rms, peak * 0.995)
        average = average * 0.9 + rms * 0.1
        val normal = if (peak > 1e-4) min(1.0, rms / peak) else 0.0
        envelope = if (normal > envelope) envelope + (normal - envelope) * 0.6 else envelope + (normal - envelope) * 0.15
        val beat = rms > average * 1.35 && rms > 0.01 && nowMs - lastBeatMs > 180
        if (beat) {
            lastBeatMs = nowMs
            index = (index + 1) % palette.size.coerceAtLeast(1)
        }
        val colour = palette.getOrElse(index) { Triple(255, 255, 255) }
        val silent = peak < 0.003
        val level = if (silent) minLevel else minLevel + (maxLevel - minLevel) * envelope
        return MusicFrame(colour.first, colour.second, colour.third, level.coerceIn(0.0, 1.0), beat, envelope)
    }

    /** Colour scaled to [frame]'s level, ready for [Ds22000.live]. */
    fun scaled(frame: MusicFrame): Triple<Int, Int, Int> {
        val l = frame.level
        return Triple((frame.r * l).toInt(), (frame.g * l).toInt(), (frame.b * l).toInt())
    }
}

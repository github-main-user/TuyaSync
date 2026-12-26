package app.tuyasync.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MusicSpectrumTest {
    private val settings = WhiteMusic(mode = MusicMode.BEAT, minimum = 40, maximum = 800)
    private val silence = ShortArray(MusicSpectrum.SAMPLES)

    private fun tone(hz: Int, amplitude: Int = 16000) = ShortArray(MusicSpectrum.SAMPLES) {
        (amplitude * sin(2 * PI * it * hz / MusicSpectrum.SAMPLE_RATE)).toInt().toShort()
    }

    @Test
    fun `bass responds on the first frame without flashing to maximum`() {
        val analyzer = MusicSpectrum()
        assertEquals(settings.minimum, analyzer.process(silence, settings).brightness)
        val hit = analyzer.process(tone(60), settings).brightness
        assertTrue(hit in 250..420)
        val fade = List(12) { analyzer.process(silence, settings).brightness }
        assertTrue(fade.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(fade.first() in settings.minimum until hit)
        assertEquals(settings.minimum, fade.last())
    }

    @Test
    fun `bars and accents distinguish bass mids and treble`() {
        val frames = listOf(60, 1000, 12000).map { hz ->
            val analyzer = MusicSpectrum()
            val samples = tone(hz)
            List(25) { analyzer.process(samples, settings) }.maxBy { it.brightness }
        }
        val peaks = frames.map { it.bars.indexOf(it.bars.max()) }
        assertTrue(peaks[0] < peaks[1] && peaks[1] < peaks[2])
        assertTrue(frames[0].brightness > frames[1].brightness)
        assertTrue(frames[1].brightness > frames[2].brightness)
        assertTrue(frames[2].brightness > settings.minimum)
    }

    @Test
    fun `alternating treble bursts do not flicker over steady music`() {
        val analyzer = MusicSpectrum()
        val mids = tone(1000, 9000)
        val hats = tone(12000, 15000)
        val mix = ShortArray(mids.size) { (mids[it] + hats[it]).toShort() }
        val levels = List(80) { analyzer.process(if (it % 2 == 0) mids else mix, settings).brightness }
        val settled = levels.takeLast(40)
        assertTrue(settled.max() - settled.min() <= 12)
        assertTrue(settled.zipWithNext().count { (a, b) -> a != b } < 5)
    }

    @Test
    fun `moderate bass gets less than half the light of a strong beat`() {
        fun hit(amplitude: Int): Int {
            val analyzer = MusicSpectrum()
            analyzer.process(tone(60), settings)
            repeat(15) { analyzer.process(silence, settings) }
            return analyzer.process(tone(60, amplitude), settings).brightness - settings.minimum
        }
        assertTrue(hit(8000) < hit(16000) / 2)
    }

    @Test
    fun `limits cannot cross and apply immediately during a beat`() {
        val analyzer = MusicSpectrum()
        val strong = settings.copy(bass = 200)
        val beat = tone(60)
        repeat(3) { analyzer.process(beat, strong) }
        val capped = strong.withMaximum(0.25f)
        assertEquals(250, analyzer.process(beat, capped).brightness)
        assertEquals(250, capped.withMinimum(0.8f).minimum)
        assertEquals(40, capped.withMaximum(0.01f).maximum)
        assertEquals(10, capped.withMinimum(0f).minimum)
    }

    @Test
    fun `sensitivity and decay adjust bass response independently`() {
        fun pulse(bass: Int, decay: Int): List<Int> {
            val analyzer = MusicSpectrum()
            return listOf(tone(75), silence).map { analyzer.process(it, settings.copy(bass = bass, decayMs = decay)).brightness }
        }
        val normal = pulse(100, 200)
        assertTrue(pulse(30, 200).first() < normal.first())
        assertTrue(pulse(100, 400).last() > normal.last())
    }

    @Test
    fun `quieter music after a loud passage produces less light`() {
        val analyzer = MusicSpectrum()
        val loud = tone(1000)
        repeat(10) { analyzer.process(loud, settings) }
        val before = analyzer.process(loud, settings)
        val quiet = tone(1000, 4000)
        repeat(10) { analyzer.process(quiet, settings) }
        assertTrue(analyzer.process(quiet, settings).brightness < before.brightness / 2)
    }

    @Test
    fun `melody follows pitch at equal amplitude and ignores bass`() {
        val melody = settings.copy(mode = MusicMode.MELODY)
        fun level(hz: Int): Int {
            val analyzer = MusicSpectrum()
            val signal = tone(hz)
            repeat(10) { analyzer.process(signal, melody) }
            return analyzer.process(signal, melody).brightness
        }
        assertEquals(settings.minimum, level(60))
        assertTrue(level(220) > settings.minimum)
        assertTrue(level(880) > level(220))
    }

    @Test
    fun `changing mode resets the envelope without changing brightness limits`() {
        val analyzer = MusicSpectrum()
        assertTrue(analyzer.process(tone(60), settings).brightness > settings.minimum)
        val melody = settings.copy(mode = MusicMode.MELODY, melodyGain = 200)
        assertEquals(settings.minimum, analyzer.process(tone(60), melody).brightness)
        val high = tone(880)
        repeat(4) { analyzer.process(high, melody) }
        assertEquals(settings.maximum, analyzer.process(high, melody).brightness)
    }

    @Test
    fun `white stream has no RGB and never uses dim white emulation`() {
        fun command(level: Int) = Ds22000.liveWhite(level, 500).getValue(Dp.CONTROL).toString().trim('"')
        assertEquals("0" + "000000000000" + "000a01f4", command(0))
        assertEquals("0" + "000000000000" + "03e801f4", command(1000))
    }
}

package app.siliconear.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {

    /** Resamples [input] in chunks of varying length, like from a pipe, and flushes at the end. */
    private fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        val out = ArrayList<Float>()
        val r = Resampler(from, to)
        var i = 0
        for (n in generateSequence(317) { (it * 7) % 1000 + 1 }) {
            if (i >= input.size) break
            val len = minOf(n, input.size - i)
            r.process(input.copyOfRange(i, i + len), len) { out += it }
            i += len
        }
        r.flush { out += it }
        return out.toFloatArray()
    }

    private fun tone(hz: Double, rate: Int, seconds: Double = 1.0) =
        FloatArray((rate * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun rms(a: FloatArray, from: Int, to: Int) = sqrt((from until to).sumOf { a[it].toDouble() * a[it] } / (to - from))

    @Test
    fun downsamplingKeepsDurationAndShape() {
        val out = resample(tone(440.0, 48_000), 48_000, 16_000)
        assertTrue("length ${out.size}", abs(out.size - 16_000) <= 2)
        for (k in 100 until 15_900 step 97) {
            val expected = (0.5 * sin(2 * PI * 440 * k / 16_000.0)).toFloat()
            assertTrue("sample $k: ${out[k]} vs $expected", abs(out[k] - expected) < 0.01f)
        }
    }

    @Test
    fun frequenciesAboveTheNewNyquistAreRemoved() {
        // 10 kHz can't exist at 16 kHz; linear interpolation folded it to 6 kHz at almost full level.
        for (from in listOf(22_050, 44_100, 48_000)) {
            val out = resample(tone(10_000.0, from), from, 16_000)
            val level = rms(out, 500, out.size - 500)
            assertTrue("$from Hz: residue $level", level < 0.005)
        }
    }

    @Test
    fun speechBandPassesAt22050() {
        val out = resample(tone(3_000.0, 22_050), 22_050, 16_000)
        assertEquals(0.5 / sqrt(2.0), rms(out, 500, out.size - 500), 0.01)
    }

    @Test
    fun upsamplingKeepsTheSignal() {
        val out = resample(tone(1_000.0, 8_000), 8_000, 16_000)
        assertTrue("length ${out.size}", abs(out.size - 16_000) <= 2)
        for (k in 200 until 15_800 step 89) {
            val expected = (0.5 * sin(2 * PI * 1_000 * k / 16_000.0)).toFloat()
            assertTrue("sample $k: ${out[k]} vs $expected", abs(out[k] - expected) < 0.01f)
        }
    }

    @Test
    fun sameRateIsPassedThrough() {
        val input = tone(440.0, 16_000, 0.1)
        assertTrue(input.contentEquals(resample(input, 16_000, 16_000)))
    }
}

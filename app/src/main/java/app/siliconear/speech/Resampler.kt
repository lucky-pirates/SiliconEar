package app.siliconear.speech

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Sample rate conversion in chunks with a windowed-sinc low-pass filter. No Android dependency.
 *
 * The filter removes everything above the lower of the two Nyquist frequencies (with a 5 % margin), so
 * downsampling, e.g. 22.05 or 48 kHz → 16 kHz, doesn't fold high frequencies into the speech band. Plain
 * linear interpolation did, and that was enough to make Canary return an empty translation for a piece.
 *
 * The kernel is tabulated ([PHASES] values per input sample, linear interpolation between them), so the
 * cost is one multiply-add per tap. Output lags the input by half the kernel; [flush] emits the rest at the
 * end of the stream.
 */
class Resampler(private val from: Int, private val to: Int) {
    init { require(from > 0 && to > 0) { "invalid sample rate $from → $to Hz" } }

    private val step = from.toDouble() / to
    /** Cutoff in cycles per input sample. */
    private val fc = 0.5 * min(1.0, to.toDouble() / from) * 0.95
    /** Half length of the kernel in input samples ([ZEROS] zero crossings of the sinc on each side). */
    private val half = ceil(ZEROS / (2 * fc)).toInt()
    private val table = FloatArray(half * PHASES + 2) { i ->
        val d = i.toDouble() / PHASES
        if (d >= half) 0f else (2 * fc * sinc(2 * fc * d) * (0.5 + 0.5 * cos(PI * d / half))).toFloat()
    }

    /** Received samples not needed any more are dropped; [start] is the stream index of `buf[0]`. */
    private var buf = FloatArray(0)
    private var start = 0L
    private var size = 0
    /** Stream position (in input samples) of the next output sample. */
    private var t = 0.0
    /** Stream length at [flush]: outputs past the real end are not emitted. */
    private var end = Long.MAX_VALUE

    fun process(input: FloatArray, count: Int, emit: (Float) -> Unit) {
        if (count <= 0) return
        if (from == to) { for (i in 0 until count) emit(input[i]); return }
        append(input, count)
        val total = start + size
        while (floor(t).toLong() + half < total && t < end) {
            val k0 = floor(t).toLong()
            var sum = 0f
            for (k in max(k0 - half + 1, start)..k0 + half) sum += buf[(k - start).toInt()] * kernel(t - k)
            emit(sum)
            t += step
        }
        // keep only what the next outputs still need
        val keep = max(floor(t).toLong() - half + 1, start)
        val drop = min((keep - start).toInt(), size)
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, size - drop)
            size -= drop
            start += drop
        }
    }

    /** End of the stream: emits the samples still held back by the filter. */
    fun flush(emit: (Float) -> Unit) {
        if (from == to || size == 0) return
        end = start + size
        process(FloatArray(half + 1), half + 1, emit)
    }

    private fun append(input: FloatArray, count: Int) {
        if (size + count > buf.size) buf = buf.copyOf(max(size + count, buf.size * 2))
        System.arraycopy(input, 0, buf, size, count)
        size += count
    }

    private fun kernel(d: Double): Float {
        val a = abs(d) * PHASES
        val i = a.toInt()
        if (i >= table.size - 1) return 0f
        val f = (a - i).toFloat()
        return table[i] + (table[i + 1] - table[i]) * f
    }

    private companion object {
        const val ZEROS = 16
        const val PHASES = 256
        fun sinc(x: Double) = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
    }
}

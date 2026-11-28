package app.siliconear.canary

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Log-mel features for Canary and Parakeet, the same as ParakeetFeatureExtractor in Transformers:
 * pre-emphasis 0.97 → STFT (n_fft 512, non-periodic Hann window 400 centred, hop 160, center, zero padding) →
 * |X|² → 128 mel filters (slaney) → log(x + 2⁻²⁴) → per-band normalisation over the valid frames.
 *
 * [melFilters] is a [128 × 257] row-major matrix (the model's mel_filters.bin).
 * No Android dependency.
 */
class LogMel(private val melFilters: FloatArray) {

    companion object {
        const val RATE = 16_000
        const val N_FFT = 512
        const val WIN = 400
        const val HOP = 160
        const val MELS = 128
        private const val BINS = N_FFT / 2 + 1
        private const val PREEMPHASIS = 0.97f
        private const val LOG_GUARD = 5.9604645e-8f // 2^-24
        private const val EPSILON = 1e-5f

        /** Number of frames for [samples] samples (center STFT). */
        fun frames(samples: Int) = samples / HOP + 1

        /** Valid frames (normalisation and mask); the last frame is padding. */
        fun validFrames(samples: Int) = samples / HOP

        /** Valid encoder output positions after 8× subsampling (3 convolutions, stride 2, kernel 3, padding 1). */
        fun encoderPositions(validFrames: Int): Int {
            var n = validFrames
            repeat(3) { n = (n - 1) / 2 + 1 }
            return n
        }
    }

    init {
        require(melFilters.size == MELS * BINS) { "mel filters: ${melFilters.size} values, expected ${MELS * BINS}" }
    }

    /** Non-periodic Hann window of length 400 centred in a 512-point frame. */
    private val window = FloatArray(N_FFT).also { w ->
        val left = (N_FFT - WIN) / 2
        for (n in 0 until WIN) w[left + n] = (0.5 - 0.5 * cos(2 * PI * n / (WIN - 1))).toFloat()
    }
    private val cosT = DoubleArray(N_FFT / 2) { cos(-2 * PI * it / N_FFT) }
    private val sinT = DoubleArray(N_FFT / 2) { sin(-2 * PI * it / N_FFT) }
    private val bitRev = IntArray(N_FFT).also { r ->
        val bits = Integer.numberOfTrailingZeros(N_FFT)
        for (i in 0 until N_FFT) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /**
     * Features [frames × 128] row-major into [out] (if it is larger, the rest stays zero).
     * Returns the number of valid frames. [pcm] is 16 kHz mono PCM16.
     */
    fun compute(pcm: ShortArray, out: FloatArray = FloatArray(frames(pcm.size) * MELS)): Int {
        val n = pcm.size
        val total = frames(n)
        val valid = validFrames(n)
        require(out.size >= total * MELS) { "output is too small" }
        out.fill(0f)
        // pre-emphasis, audio in the range [-1, 1)
        val x = FloatArray(n)
        for (i in 0 until n) {
            val s = pcm[i] / 32768f
            x[i] = if (i == 0) s else s - PREEMPHASIS * (pcm[i - 1] / 32768f)
        }
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        val power = FloatArray(BINS)
        val pad = N_FFT / 2
        for (t in 0 until total) {
            val start = t * HOP - pad
            for (k in 0 until N_FFT) {
                val idx = start + k
                val v = if (idx in 0 until n) x[idx] else 0f
                re[bitRev[k]] = (v * window[k]).toDouble()
                im[bitRev[k]] = 0.0
            }
            fft(re, im)
            for (b in 0 until BINS) power[b] = (re[b] * re[b] + im[b] * im[b]).toFloat()
            val row = t * MELS
            for (m in 0 until MELS) {
                var s = 0f
                val f = m * BINS
                for (b in 0 until BINS) s += melFilters[f + b] * power[b]
                out[row + m] = ln(s + LOG_GUARD)
            }
        }
        // normalise each band over the valid frames (standard deviation with n-1), padding = 0
        for (m in 0 until MELS) {
            var mean = 0.0
            for (t in 0 until valid) mean += out[t * MELS + m]
            mean /= valid
            var v = 0.0
            for (t in 0 until valid) { val d = out[t * MELS + m] - mean; v += d * d }
            val std = sqrt(v / (valid - 1).coerceAtLeast(1))
            for (t in 0 until total) {
                out[t * MELS + m] = if (t < valid) ((out[t * MELS + m] - mean) / (std + EPSILON)).toFloat() else 0f
            }
        }
        return valid
    }

    /** In-place radix-2 FFT, input already in bit-reversed order. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        var size = 2
        while (size <= N_FFT) {
            val half = size / 2
            val step = N_FFT / size
            var i = 0
            while (i < N_FFT) {
                for (j in 0 until half) {
                    val c = cosT[j * step]; val s = sinT[j * step]
                    val a = i + j; val b = a + half
                    val tr = re[b] * c - im[b] * s
                    val ti = re[b] * s + im[b] * c
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                }
                i += size
            }
            size *= 2
        }
    }
}

package app.siliconear.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decides per 100 ms frame whether someone is speaking. Loudness is measured without low tones (below ~250 Hz),
 * because car or wind noise is mostly rumble that would otherwise mask normal speech. The audio itself is not changed.
 *
 * The threshold adapts to background noise: speech must start [START_DB] above the noise,
 * while speaking [KEEP_DB] is enough (a normal voice after a louder start still counts as speech).
 */
class SpeechGate(rate: Int) {

    companion object {
        /** Lowest speech threshold in dBFS (after removing low tones). A quiet room ~ −75, speech −40 and above. */
        const val FLOOR_DB = -48.0
        const val START_DB = 8.0
        const val KEEP_DB = 5.0
        /** Background noise = quietest frame of the last 3 s (there are always gaps between words). */
        private const val NOISE_WINDOW = 30
        /** How many dB per frame the noise estimate may rise (so continuous speech doesn't push it up quickly). */
        private const val NOISE_RISE_DB = 0.3
        private const val CUTOFF_HZ = 250.0
    }

    /** [db] frame loudness, [threshold] the threshold in effect, [speech] = the frame counts as speech. */
    data class Frame(val db: Double, val threshold: Double, val speech: Boolean)

    // High-pass filter (2nd order Butterworth).
    private val b0: Double; private val b1: Double; private val b2: Double
    private val a1: Double; private val a2: Double
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    init {
        val w0 = 2 * PI * CUTOFF_HZ / rate
        val alpha = sin(w0) / (2 * sqrt(0.5))
        val c = cos(w0)
        val a0 = 1 + alpha
        b0 = (1 + c) / 2 / a0; b1 = -(1 + c) / a0; b2 = (1 + c) / 2 / a0
        a1 = -2 * c / a0; a2 = (1 - alpha) / a0
    }

    private val recent = ArrayDeque<Double>()
    private var noise: Double? = null
    private var loudFrames = 0

    /** Speech was heard (at least 0.3 s above the threshold; a short click doesn't count). */
    var heard = false
        private set

    /** Background noise estimate in dBFS. */
    val noiseDb: Double? get() = noise

    fun frame(pcm: ShortArray): Frame {
        val db = filteredDb(pcm)
        recent.addLast(db)
        if (recent.size > NOISE_WINDOW) recent.removeFirst()
        // Noise is estimated from the first frame: in a car it is above the fixed floor, and if the floor applied,
        // the rumble would count as speech right away and the silence countdown would run while talking.
        val low = recent.min()
        val prev = noise
        val n = if (prev == null || low <= prev) low else minOf(low, prev + NOISE_RISE_DB)
        noise = n
        val start = maxOf(FLOOR_DB, n + START_DB)
        val keep = maxOf(FLOOR_DB, n + KEEP_DB)
        val threshold = if (heard) keep else start
        if (!heard && db > start && ++loudFrames >= 3) heard = true
        return Frame(db, threshold, db > threshold)
    }

    private fun filteredDb(pcm: ShortArray): Double {
        if (pcm.isEmpty()) return -90.0
        var sum = 0.0
        for (s in pcm) {
            val x = s.toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            sum += y * y
        }
        val rms = sqrt(sum / pcm.size) / Short.MAX_VALUE
        return if (rms <= 1e-9) -90.0 else 20 * log10(rms)
    }
}

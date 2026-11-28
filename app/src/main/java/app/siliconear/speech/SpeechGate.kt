package app.siliconear.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rozhoduje po 100 ms úsekoch, či sa hovorí. Hlasitosť meria bez hlbokých tónov (pod ~250 Hz),
 * lebo hluk auta či vetra je hlavne dunenie, ktoré by inak prekrylo bežnú reč. Zvuk na prepis sa nemení.
 *
 * Hranica sa prispôsobuje hluku pozadia: na začiatok reči treba byť o [START_DB] nad hlukom,
 * kým sa hovorí, stačí [KEEP_DB] (normálny hlas po hlasnejšom začiatku ešte stále počíta ako reč).
 */
class SpeechGate(rate: Int) {

    companion object {
        /** Najnižšia hranica reči v dBFS (po odfiltrovaní hlbokých tónov). Ticho v izbe ~ −75, reč −40 a vyššie. */
        const val FLOOR_DB = -48.0
        const val START_DB = 8.0
        const val KEEP_DB = 5.0
        /** Hluk pozadia = najtichší úsek za posledné 3 s (medzi slovami sú vždy medzery). */
        private const val NOISE_WINDOW = 30
        /** O koľko dB za úsek môže odhad hluku stúpnuť (súvislá reč ho tak rýchlo nevytlačí nahor). */
        private const val NOISE_RISE_DB = 0.3
        private const val CUTOFF_HZ = 250.0
    }

    /** [db] hlasitosť úseku, [threshold] platná hranica, [speech] = úsek sa počíta ako reč. */
    data class Frame(val db: Double, val threshold: Double, val speech: Boolean)

    // Hornopriepustný filter (Butterworth 2. rádu).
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

    /** Zachytila sa reč (aspoň 0,3 s nad hranicou; krátke cvaknutie sa nepočíta). */
    var heard = false
        private set

    /** Odhad hluku pozadia v dBFS. */
    val noiseDb: Double? get() = noise

    fun frame(pcm: ShortArray): Frame {
        val db = filteredDb(pcm)
        recent.addLast(db)
        if (recent.size > NOISE_WINDOW) recent.removeFirst()
        // Hluk sa odhaduje od prvého úseku: v aute je nad pevnou hranicou, a keby platila ona,
        // dunenie by sa hneď počítalo ako reč a odpočet ticha by bežal počas rozprávania.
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

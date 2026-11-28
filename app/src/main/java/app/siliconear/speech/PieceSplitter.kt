package app.siliconear.speech

/**
 * Delí nahrávku na kúsky, ktoré model prepíše naraz (Canary najviac 9,99 s; prevzaté z Hermesoidu,
 * kde boli kúsky do 50 s – odtiaľ predvolené hodnoty v testoch).
 * Kúsok má najviac [maxSamples]; strih je v najtichšom 100 ms úseku medzi [minSamples]
 * a [maxSamples], teda spravidla v pauze medzi slovami. Kúsky odchádzajú počas nahrávania,
 * takže dlhá reč je z väčšej časti prepísaná, kým používateľ dohovorí. Bez závislosti na Androide.
 */
class PieceSplitter(
    sampleRate: Int = 16_000,
    private val minSamples: Int = sampleRate * 30,
    private val maxSamples: Int = sampleRate * 50,
    private val frame: Int = sampleRate / 10,
    /** Posledný kúsok kratší ako toto (0,3 s) neobsahuje slová. */
    private val minLast: Int = sampleRate * 3 / 10,
    private val onPiece: (pcm: ShortArray, last: Boolean) -> Unit,
) {
    private var buffer = ShortArray(maxSamples + sampleRate)
    private var size = 0
    var pieces = 0
        private set

    fun write(pcm: ShortArray, count: Int = pcm.size) {
        var offset = 0
        while (offset < count) {
            val n = minOf(count - offset, buffer.size - size)
            System.arraycopy(pcm, offset, buffer, size, n)
            size += n
            offset += n
            if (size >= maxSamples) cut()
        }
    }

    /** Koniec nahrávania: zvyšok ako posledný kúsok (aj prázdny, aby príjemca vedel, že je koniec). */
    fun finish() {
        val rest = if (size >= minLast) buffer.copyOf(size) else ShortArray(0)
        size = 0
        pieces++
        onPiece(rest, true)
    }

    private fun cut() {
        val at = quietestCut()
        val piece = buffer.copyOf(at)
        System.arraycopy(buffer, at, buffer, 0, size - at)
        size -= at
        pieces++
        onPiece(piece, false)
    }

    /** Index začiatku najtichšieho okna medzi min a max (podľa súčtu absolútnych hodnôt). */
    internal fun quietestCut(): Int {
        var best = maxSamples
        var bestEnergy = Long.MAX_VALUE
        var start = minSamples
        while (start + frame <= maxSamples) {
            var energy = 0L
            for (i in start until start + frame) energy += kotlin.math.abs(buffer[i].toInt())
            if (energy < bestEnergy) { bestEnergy = energy; best = start + frame / 2 }
            start += frame
        }
        return best
    }
}

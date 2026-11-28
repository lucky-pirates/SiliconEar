package app.siliconear.speech

/**
 * Splits a recording into pieces the model transcribes at once (Canary at most 9.99 s; taken from
 * Hermesoid, where pieces were up to 50 s – hence the defaults used in the tests).
 * A piece has at most [maxSamples]; it is cut in the quietest 100 ms window between [minSamples]
 * and [maxSamples], usually in a pause between words. Pieces leave while recording, so long speech
 * is mostly transcribed by the time the user stops. No Android dependency.
 */
class PieceSplitter(
    sampleRate: Int = 16_000,
    private val minSamples: Int = sampleRate * 30,
    private val maxSamples: Int = sampleRate * 50,
    private val frame: Int = sampleRate / 10,
    /** A last piece shorter than this (0.3 s) contains no words. */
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

    /** End of recording: the rest as the last piece (even empty, so the receiver knows it's the end). */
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

    /** Start index of the quietest window between min and max (by the sum of absolute values). */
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

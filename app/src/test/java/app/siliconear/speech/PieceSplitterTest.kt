package app.siliconear.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PieceSplitterTest {

    private fun loud(n: Int) = ShortArray(n) { if (it % 2 == 0) 8000 else -8000 }

    @Test
    fun shortRecordingIsOneLastPiece() {
        val pieces = mutableListOf<Pair<Int, Boolean>>()
        val s = PieceSplitter(sampleRate = 100) { pcm, last -> pieces += pcm.size to last }
        s.write(loud(500)) // 5 s
        s.finish()
        assertEquals(listOf(500 to true), pieces)
    }

    @Test
    fun longRecordingIsCutInTheQuietGap() {
        val rate = 100
        val pieces = mutableListOf<Pair<Int, Boolean>>()
        val s = PieceSplitter(sampleRate = rate) { pcm, last -> pieces += pcm.size to last }
        // 40 s of speech, 1 s of silence, then another 40 s of speech.
        s.write(loud(40 * rate))
        s.write(ShortArray(rate))
        s.write(loud(40 * rate))
        s.finish()
        assertEquals(2, pieces.size)
        val first = pieces[0].first
        assertTrue("strih v tichu, bol $first", first in 40 * rate..41 * rate)
        assertEquals(false, pieces[0].second)
        assertEquals(81 * rate - first to true, pieces[1])
    }

    @Test
    fun everyPieceStaysUnderTheLimit() {
        val rate = 100
        val sizes = mutableListOf<Int>()
        val s = PieceSplitter(sampleRate = rate) { pcm, _ -> sizes += pcm.size }
        repeat(300) { s.write(loud(rate)) } // 5 minutes without a pause
        s.finish()
        assertTrue(sizes.all { it <= 50 * rate })
        assertEquals(300 * rate, sizes.sum())
    }

    @Test
    fun tinyTailIsEmptyLastPiece() {
        val pieces = mutableListOf<Pair<Int, Boolean>>()
        val s = PieceSplitter(sampleRate = 100) { pcm, last -> pieces += pcm.size to last }
        s.write(ShortArray(10))
        s.finish()
        assertEquals(listOf(0 to true), pieces)
    }
}

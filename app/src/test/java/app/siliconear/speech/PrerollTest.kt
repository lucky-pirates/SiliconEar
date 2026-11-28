package app.siliconear.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrerollTest {

    private fun frame(n: Int, v: Short) = ShortArray(n) { v }

    @Test
    fun keepsOnlyLastSecondBeforeSpeech() {
        val p = Preroll(maxSamples = 1000)
        // 5 s of "silence" in 100 ms frames (value = frame number)
        for (i in 0 until 50) p.add(frame(100, i.toShort()))
        val kept = p.drain()
        assertEquals(1000, kept.sumOf { it.size })
        // the last 10 frames, in order
        assertEquals((40 until 50).map { it.toShort() }, kept.map { it[0] })
        assertEquals(4000L, p.dropped)
    }

    @Test
    fun shortWaitKeepsEverything() {
        val p = Preroll(maxSamples = 1000)
        repeat(3) { p.add(frame(100, 1)) }
        assertEquals(300, p.drain().sumOf { it.size })
        assertEquals(0L, p.dropped)
        assertTrue(p.drain().isEmpty())
    }
}

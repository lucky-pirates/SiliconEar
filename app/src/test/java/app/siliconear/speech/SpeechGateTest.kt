package app.siliconear.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SpeechGateTest {

    private val rate = 16_000
    private val frame = rate / 10
    private val random = Random(7)
    private var t = 0

    /** 100 ms of audio: rumble [rumble] (60 Hz), hiss [hiss] and a "voice" [voice] (a 700 Hz tone). */
    private fun chunk(rumble: Double, hiss: Double, voice: Double) = ShortArray(frame) {
        val s = t++.toDouble() / rate
        val v = rumble * sin(2 * PI * 60 * s) + hiss * (random.nextDouble() * 2 - 1) + voice * sin(2 * PI * 700 * s)
        v.coerceIn(-32768.0, 32767.0).toInt().toShort()
    }

    @Test
    fun normalVoiceInCarRumbleStaysSpeechAfterLoudStart() {
        val g = SpeechGate(rate)
        // 2 s of car: strong rumble, a little hiss. Must not count as speech, not even at the start.
        repeat(20) { g.frame(chunk(8000.0, 250.0, 0.0)) }
        assertFalse(g.heard)
        // A loud start…
        repeat(5) { g.frame(chunk(8000.0, 250.0, 3000.0)) }
        assertTrue(g.heard)
        // …then 8 s of normal voice (weaker than the rumble), with short gaps between words.
        var spoken = 0; var counted = 0
        repeat(80) { i ->
            val word = i % 5 != 4
            val f = g.frame(chunk(8000.0, 250.0, if (word) 900.0 else 0.0))
            if (word) { spoken++; if (f.speech) counted++ }
        }
        assertTrue("speech detected in $counted of $spoken frames", counted >= spoken * 0.95)
        // Silence (just the car) is no longer speech.
        repeat(10) { g.frame(chunk(8000.0, 250.0, 0.0)) }
        assertFalse(g.frame(chunk(8000.0, 250.0, 0.0)).speech)
    }

    @Test
    fun shortClickInQuietRoomIsNotSpeech() {
        val g = SpeechGate(rate)
        repeat(15) { g.frame(chunk(0.0, 10.0, 0.0)) }
        g.frame(chunk(0.0, 10.0, 5000.0))
        repeat(10) { g.frame(chunk(0.0, 10.0, 0.0)) }
        assertFalse(g.heard)
    }

    @Test
    fun speechInQuietRoomIsHeard() {
        val g = SpeechGate(rate)
        repeat(15) { g.frame(chunk(0.0, 10.0, 0.0)) }
        repeat(4) { g.frame(chunk(0.0, 10.0, 1500.0)) }
        assertTrue(g.heard)
    }

    @Test
    fun speechRightFromTheStartIsHeard() {
        // Speaking right from opening the panel (in a car); the gaps between words reveal the noise.
        val g = SpeechGate(rate)
        repeat(30) { i -> g.frame(chunk(8000.0, 250.0, if (i % 5 != 4) 1500.0 else 0.0)) }
        assertTrue(g.heard)
    }
}

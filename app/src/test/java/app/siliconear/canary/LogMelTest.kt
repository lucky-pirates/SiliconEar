package app.siliconear.canary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class LogMelTest {

    private fun bytes(name: String): ByteBuffer {
        val candidates = listOf("src/test/resources/canary/$name", "src/main/assets/models/canary-1b-v2-g5/$name")
        val f = candidates.map { File(it) }.first { it.exists() }
        return ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun floats(name: String) = bytes(name).asFloatBuffer().let { b -> FloatArray(b.remaining()).also { b.get(it) } }

    @Test
    fun matchesParakeetFeatureExtractor() {
        // Expected values from Transformers (ParakeetFeatureExtractor): 2.37 s of tones and noise.
        val pcm = bytes("logmel_pcm16.bin").asShortBuffer().let { b -> ShortArray(b.remaining()).also { b.get(it) } }
        val expected = floats("logmel_expected.bin")
        val mel = LogMel(floats("mel_filters.bin"))
        val out = FloatArray(LogMel.frames(pcm.size) * LogMel.MELS)
        val valid = mel.compute(pcm, out)
        assertEquals(237, valid)
        assertEquals(expected.size, out.size)
        var maxDiff = 0f
        for (i in out.indices) maxDiff = maxOf(maxDiff, abs(out[i] - expected[i]))
        assertTrue("largest difference $maxDiff", maxDiff < 1e-3f)
    }

    @Test
    fun encoderPositionsMatchSubsampling() {
        assertEquals(88, LogMel.encoderPositions(698))
        assertEquals(125, LogMel.encoderPositions(1000))
        assertEquals(1, LogMel.encoderPositions(1))
    }
}

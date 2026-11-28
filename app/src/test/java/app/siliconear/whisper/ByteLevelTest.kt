package app.siliconear.whisper

import org.junit.Assert.assertEquals
import org.junit.Test

class ByteLevelTest {
    /** The opposite direction (bytes_to_unicode), only for the test. */
    private fun encode(text: String): String {
        val bs = ((33..126) + (161..172) + (174..255)).toMutableList()
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0 until 256) if (b !in bs) { bs += b; cs += 256 + n; n++ }
        val map = bs.indices.associate { bs[it] to cs[it].toChar() }
        return text.toByteArray(Charsets.UTF_8).joinToString("") { map.getValue(it.toInt() and 0xff).toString() }
    }

    @Test
    fun spacesAndAscii() {
        assertEquals(" Hello world", ByteLevel.decode(listOf("ĠHello", "Ġworld")))
    }

    @Test
    fun slovakDiacriticsSplitAcrossTokens() {
        val enc = encode(" Pýtam sa ťa.")
        // split into one token character each: the bytes of "ť" end up in different tokens
        assertEquals(" Pýtam sa ťa.", ByteLevel.decode(enc.map { it.toString() }))
    }
}

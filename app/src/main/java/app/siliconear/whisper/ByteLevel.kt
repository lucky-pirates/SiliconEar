package app.siliconear.whisper

/**
 * Byte-level BPE (GPT-2, Whisper): tokens are UTF-8 bytes mapped to printable characters
 * (`bytes_to_unicode`). The text is turned back into bytes and decoded as UTF-8, so a character
 * split across several tokens ("ť" = 2 bytes) comes out right. No Android dependency.
 */
object ByteLevel {
    /** Token character → byte (the inverse of GPT-2's `bytes_to_unicode`). */
    private val charToByte: Map<Char, Int> = run {
        val bs = ((33..126) + (161..172) + (174..255)).toMutableList()
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0 until 256) if (b !in bs) { bs += b; cs += 256 + n; n++ }
        bs.indices.associate { cs[it].toChar() to bs[it] }
    }

    fun decode(pieces: List<String>): String {
        val out = java.io.ByteArrayOutputStream()
        for (p in pieces) for (ch in p) {
            val b = charToByte[ch]
            if (b != null) out.write(b) else out.write(ch.toString().toByteArray(Charsets.UTF_8))
        }
        return out.toString(Charsets.UTF_8.name())
    }
}

package app.siliconear.whisper

/**
 * Byte-level BPE (GPT-2, Whisper): tokeny sú bajty UTF-8 prepísané na tlačiteľné znaky
 * (`bytes_to_unicode`). Text sa skladá spätne na bajty a tie sa dekódujú ako UTF-8, takže znak
 * rozdelený do viacerých tokenov („ť“ = 2 bajty) sa poskladá správne. Bez závislosti na Androide.
 */
object ByteLevel {
    /** Znak tokenu → bajt (inverzia `bytes_to_unicode` z GPT-2). */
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

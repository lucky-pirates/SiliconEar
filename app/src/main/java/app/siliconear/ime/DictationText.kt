package app.siliconear.ime

/**
 * Úprava prepisu pred vložením do textového poľa podľa textu pred kurzorom. Bez závislosti na Androide.
 *
 * - Medzera pred textom, ak pred kurzorom nie je medzera, nový riadok alebo začiatok poľa
 *   (a nie je to otváracia zátvorka či úvodzovka).
 * - Diktovanie do stredu vety: model začína veľkým písmenom, ale ak pred kurzorom nie je koniec
 *   vety (. ! ? …) ani začiatok poľa, prvé písmeno sa zmenší – okrem skratiek („NATO“) a „I“.
 */
object DictationText {
    private val SENTENCE_END = setOf('.', '!', '?', '…')
    private val NO_SPACE_AFTER = setOf('(', '[', '{', '"', '„', '‚', '\'', '«', '»', '/', '-')

    fun prepare(before: CharSequence?, text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        val b = before?.toString().orEmpty()
        val last = b.lastOrNull()
        val space = if (last == null || last.isWhitespace() || last in NO_SPACE_AFTER) "" else " "
        val prev = b.trimEnd().lastOrNull()
        // nový riadok (aj s medzerami za ním) = začiatok vety
        val newLine = '\n' in b.takeLastWhile { it.isWhitespace() }
        val midSentence = prev != null && prev !in SENTENCE_END && !newLine
        return space + if (midSentence) lowerFirst(t) else t
    }

    private fun lowerFirst(t: String): String {
        val first = t.first()
        if (!first.isUpperCase()) return t
        val second = t.getOrNull(1)
        // skratka (NATO, EÚ) alebo samostatné „I“ v angličtine – nechať
        if (second != null && second.isUpperCase()) return t
        if (first == 'I' && (second == null || !second.isLetter())) return t
        return first.lowercaseChar() + t.substring(1)
    }
}

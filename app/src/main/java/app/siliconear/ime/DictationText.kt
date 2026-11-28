package app.siliconear.ime

/**
 * Adjusts a transcript before inserting it into a text field, based on the text before the cursor. No Android dependency.
 *
 * - A space before the text unless the cursor follows a space, a new line or the start of the field
 *   (or an opening bracket or quote).
 * - Dictating mid-sentence: the model starts with a capital letter, but if the cursor doesn't follow the end
 *   of a sentence (. ! ? …) or the start of the field, the first letter is lowered – except acronyms ("NATO") and "I".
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
        // a new line (even followed by spaces) = start of a sentence
        val newLine = '\n' in b.takeLastWhile { it.isWhitespace() }
        val midSentence = prev != null && prev !in SENTENCE_END && !newLine
        return space + if (midSentence) lowerFirst(t) else t
    }

    private fun lowerFirst(t: String): String {
        val first = t.first()
        if (!first.isUpperCase()) return t
        val second = t.getOrNull(1)
        // an acronym (NATO, EÚ) or a standalone English "I" – leave it
        if (second != null && second.isUpperCase()) return t
        if (first == 'I' && (second == null || !second.isLetter())) return t
        return first.lowercaseChar() + t.substring(1)
    }
}

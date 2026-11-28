package app.siliconear.speech

import java.text.Normalizer

/**
 * The user's fixes applied to transcripts. No Android dependency.
 *
 * - [corrections]: pairs "recognized → replace with". Whole words or phrases, case-insensitive;
 *   if the found text starts with a capital letter (start of a sentence), so does the replacement.
 * - [dictionary]: words and phrases to keep in exactly this form ("SiliconEar", "Hermesoid").
 *   A word or adjacent words that differ only slightly from an entry (ignoring accents and case,
 *   also joined or split: "silicon ear") are replaced by the entry. A typo is tolerated only from
 *   7 characters (two from 10); shorter entries only when they differ in accents, case or a space.
 */
class TextFixer(
    private val corrections: List<Pair<String, String>> = emptyList(),
    private val dictionary: List<String> = emptyList(),
) {
    val isEmpty get() = corrections.isEmpty() && dictionary.isEmpty()

    private val correctionRegex = corrections.filter { it.first.isNotBlank() }.map { (from, to) ->
        Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(from.trim()) + "(?![\\p{L}\\p{N}])", setOf(RegexOption.IGNORE_CASE)) to to
    }
    private val dict = dictionary.map { it.trim() }.filter { it.length >= MIN_LEN }.distinct().map { it to norm(it) }

    fun apply(text: String): String {
        if (isEmpty || text.isBlank()) return text
        var t = text
        for ((re, to) in correctionRegex) {
            t = re.replace(t) { m -> matchCase(m.value, to) }
        }
        if (dict.isNotEmpty()) t = applyDictionary(t)
        return t
    }

    private fun applyDictionary(text: String): String {
        val words = WORD.findAll(text).toList()
        if (words.isEmpty()) return text
        val sb = StringBuilder()
        var last = 0
        var i = 0
        while (i < words.size) {
            var best: Triple<Int, String, Int>? = null // (word count, replacement, distance)
            for ((entry, normEntry) in dict) {
                val parts = entry.count { it == ' ' } + 1
                for (n in maxOf(1, parts - 1)..minOf(parts + 1, words.size - i)) {
                    val span = words.subList(i, i + n)
                    // adjacent words must be separated by a single space
                    if ((1 until n).any { k -> text.substring(span[k - 1].range.last + 1, span[k].range.first) != " " }) continue
                    val cand = norm(span.joinToString(" ") { it.value })
                    if (cand.replace(" ", "") == normEntry.replace(" ", "") && span.joinToString(" ") { it.value } == entry) {
                        best = null; break
                    }
                    val d = distance(cand.replace(" ", ""), normEntry.replace(" ", ""))
                    if (d <= allowed(normEntry.replace(" ", "").length) && cand.first() == normEntry.first() &&
                        (best == null || d < best.third || (d == best.third && n > best.first))
                    ) best = Triple(n, entry, d)
                }
            }
            if (best != null) {
                val first = words[i]
                val end = words[i + best.first - 1]
                sb.append(text, last, first.range.first)
                sb.append(best.second)
                last = end.range.last + 1
                i += best.first
            } else i++
        }
        sb.append(text, last, text.length)
        return sb.toString()
    }

    companion object {
        private const val MIN_LEN = 4
        private val WORD = Regex("[\\p{L}\\p{N}]+")

        /** How many typos are tolerated for an entry of this length. */
        private fun allowed(len: Int) = when {
            len >= 10 -> 2
            len >= 7 -> 1
            else -> 0 // short: only accents, case or a space ("tenor" ≠ "Tensor")
        }

        fun norm(s: String): String =
            Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        /** If the found text starts with a capital and the replacement with a small letter, capitalise it. */
        private fun matchCase(found: String, to: String): String {
            val f = found.firstOrNull() ?: return to
            val t = to.firstOrNull() ?: return to
            return if (f.isUpperCase() && t.isLowerCase()) t.uppercaseChar() + to.substring(1) else to
        }

        /** Damerau-Levenshtein (with adjacent transpositions). */
        fun distance(a: String, b: String): Int {
            val d = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) d[i][0] = i
            for (j in 0..b.length) d[0][j] = j
            for (i in 1..a.length) for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
            return d[a.length][b.length]
        }
    }
}

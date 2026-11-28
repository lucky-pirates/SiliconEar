package app.siliconear.speech

import java.text.Normalizer

/**
 * Úpravy prepisu podľa používateľa. Bez závislosti na Androide.
 *
 * - [corrections]: dvojice „rozpoznané → nahradiť“. Celé slová či frázy, bez ohľadu na veľkosť
 *   písmen; ak nájdený text začína veľkým písmenom (začiatok vety), náhrada tiež.
 * - [dictionary]: slová a frázy, ktoré sa majú zachovať v tomto tvare („SiliconEar“, „Hermesoid“).
 *   Slovo alebo susedné slová, ktoré sa od položky líšia len málo (bez diakritiky a veľkosti písmen,
 *   aj spojené či rozdelené: „silicon ear“), sa nahradia položkou. Preklep sa toleruje až od
 *   7 znakov (od 10 dva); kratšie položky len pri rozdiele v diakritike, veľkosti písmen či medzere.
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
            var best: Triple<Int, String, Int>? = null // (počet slov, náhrada, vzdialenosť)
            for ((entry, normEntry) in dict) {
                val parts = entry.count { it == ' ' } + 1
                for (n in maxOf(1, parts - 1)..minOf(parts + 1, words.size - i)) {
                    val span = words.subList(i, i + n)
                    // susedné slová musia byť oddelené len medzerou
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

        /** Koľko preklepov sa toleruje podľa dĺžky položky. */
        private fun allowed(len: Int) = when {
            len >= 10 -> 2
            len >= 7 -> 1
            else -> 0 // krátke: len rozdiel v diakritike, veľkosti písmen alebo medzere („tenor“ ≠ „Tensor“)
        }

        fun norm(s: String): String =
            Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        /** Ak nájdený text začína veľkým písmenom a náhrada malým, náhrada dostane veľké. */
        private fun matchCase(found: String, to: String): String {
            val f = found.firstOrNull() ?: return to
            val t = to.firstOrNull() ?: return to
            return if (f.isUpperCase() && t.isLowerCase()) t.uppercaseChar() + to.substring(1) else to
        }

        /** Damerau-Levenshtein (s výmenou susedných znakov). */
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

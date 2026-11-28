package app.siliconear.speech

/**
 * Ticho pred prvou rečou sa do prepisu neposiela: kým [SpeechGate] nezachytí reč, drží sa len
 * posledných [maxSamples] zvuku (pre-roll). Keď reč začne, pôjde do prepisu tento kúsok a za ním
 * všetko ďalšie. Pre-roll zachová tichý začiatok prvého slova (detektor potvrdí reč až po ~0,3 s
 * hlasného zvuku). Model tak nedostáva sekundy ticha, na ktorých si rád vymýšľa („Ďakujem.“),
 * a prvý úsek je plný reči. Bez závislosti na Androide.
 */
class Preroll(private val maxSamples: Int) {
    private val frames = ArrayDeque<ShortArray>()
    private var size = 0

    /** Zahodené ticho pred rečou (vzorky). */
    var dropped = 0L
        private set

    fun add(pcm: ShortArray) {
        frames.addLast(pcm)
        size += pcm.size
        while (size - frames.first().size >= maxSamples) {
            val old = frames.removeFirst()
            size -= old.size
            dropped += old.size
        }
    }

    /** Vráti držaný zvuk v poradí a vyprázdni sa. */
    fun drain(): List<ShortArray> = frames.toList().also { frames.clear(); size = 0 }
}

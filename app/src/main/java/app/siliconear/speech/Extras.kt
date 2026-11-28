package app.siliconear.speech

/**
 * Vlastné extras SiliconEar v Intente pre `SpeechRecognizer.startListening` alebo
 * `ACTION_RECOGNIZE_SPEECH`, nad rámec štandardných z `RecognizerIntent`.
 *
 * Jazyk reči je štandardný `RecognizerIntent.EXTRA_LANGUAGE` (BCP-47, napr. „sk-SK“);
 * bez neho platí jazyk z nastavení SiliconEar.
 */
object Extras {
    private const val P = "app.siliconear.extra."

    /**
     * Jazyk výstupu (BCP-47). Iný ako jazyk reči = preklad, ak ho model vie (Canary: z angličtiny
     * do všetkých jazykov a zo všetkých do angličtiny). Bez neho: rovnaký ako jazyk reči.
     */
    const val TARGET_LANGUAGE = P + "TARGET_LANGUAGE"

    /** Boolean: interpunkcia a veľké písmená (predvolene podľa nastavení, tie predvolene áno). */
    const val PUNCTUATION = P + "PUNCTUATION"

    /** String: id modelu, ak ich je nainštalovaných viac (bez neho aktívny model z nastavení). */
    const val MODEL = P + "MODEL"

    /** V Bundle výsledkov: jazyk, v ktorom je text (BCP-47). */
    const val RESULT_LANGUAGE = P + "RESULT_LANGUAGE"
}

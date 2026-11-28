package app.siliconear

import android.content.Context

/**
 * Nastavenia appky. Predvolený jazyk a preklad platia, keď volajúca appka jazyk nepošle
 * (alebo pošle len jazyk reči bez [app.siliconear.speech.Extras.TARGET_LANGUAGE]).
 */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("siliconear", Context.MODE_PRIVATE)

    fun activeModel(c: Context): String? = p(c).getString("model", null)
    fun setActiveModel(c: Context, id: String) = p(c).edit().putString("model", id).apply()

    /** Jazyk reči, keď ho volajúca appka nepošle. */
    fun sourceLanguage(c: Context): String = p(c).getString("source", null) ?: "sk"
    fun setSourceLanguage(c: Context, code: String) = p(c).edit().putString("source", code).apply()

    /** Jazyk výstupu; null = rovnaký ako jazyk reči (len prepis, bez prekladu). */
    fun targetLanguage(c: Context): String? = p(c).getString("target", null)
    fun setTargetLanguage(c: Context, code: String?) = p(c).edit().putString("target", code).apply()

    /** Jazyk reči a výstupu z nastavení, prispôsobené tomu, čo model [m] vie. */
    fun request(c: Context, m: app.siliconear.model.ModelManifest): app.siliconear.model.SpeechModel.Request =
        (app.siliconear.speech.RequestResolver.resolve(m, null, null, null,
            app.siliconear.speech.RequestResolver.Defaults(sourceLanguage(c), targetLanguage(c), punctuation(c)),
        ) as? app.siliconear.speech.RequestResolver.Result.Ok)?.request
            ?: app.siliconear.model.SpeechModel.Request(m.languages.keys.first())

    /** Opravy po prepise: dvojice „rozpoznané → nahradiť“. */
    fun corrections(c: Context): List<Pair<String, String>> = runCatching {
        val a = org.json.JSONArray(p(c).getString("corrections", "[]"))
        List(a.length()) { a.getJSONArray(it).let { x -> x.getString(0) to x.getString(1) } }
    }.getOrDefault(emptyList())
    fun setCorrections(c: Context, list: List<Pair<String, String>>) = p(c).edit()
        .putString("corrections", org.json.JSONArray(list.map { org.json.JSONArray(listOf(it.first, it.second)) }).toString()).apply()

    /** Slovník: slová a frázy, ktoré sa majú zachovať v tomto tvare. */
    fun dictionary(c: Context): List<String> = runCatching {
        val a = org.json.JSONArray(p(c).getString("dictionary", "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())
    fun setDictionary(c: Context, words: List<String>) = p(c).edit().putString("dictionary", org.json.JSONArray(words).toString()).apply()

    fun fixer(c: Context) = app.siliconear.speech.TextFixer(corrections(c), dictionary(c))

    /** Interpunkcia a veľké písmená. */
    fun punctuation(c: Context): Boolean = p(c).getBoolean("pnc", true)
    fun setPunctuation(c: Context, on: Boolean) = p(c).edit().putBoolean("pnc", on).apply()

    /** Mikrofón: [app.siliconear.speech.Microphones.AUTO] alebo kľúč zvoleného mikrofónu. */
    fun microphone(c: Context): String = p(c).getString("mic", null) ?: "auto"
    fun setMicrophone(c: Context, key: String) = p(c).edit().putString("mic", key).apply()

    /**
     * Po koľkých ms ticha po reči sa nahrávanie skončí (vlastný mikrofón). Appka, ktorá pošle
     * EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, má prednosť.
     */
    fun silenceMs(c: Context): Long = p(c).getLong("silence", 2_000L)
    fun setSilenceMs(c: Context, ms: Long) = p(c).edit().putLong("silence", ms).apply()

    /** Hlasová klávesnica: po vložení textu sa vrátiť na predošlú klávesnicu. */
    fun imeReturn(c: Context): Boolean = p(c).getBoolean("imeReturn", true)
    fun setImeReturn(c: Context, on: Boolean) = p(c).edit().putBoolean("imeReturn", on).apply()

    /** Ako dlho držať model v pamäti po poslednom prepise (min). 0 = uvoľniť hneď, -1 = stále. */
    fun keepLoadedMinutes(c: Context): Int = p(c).getInt("keep", 15)
    fun setKeepLoadedMinutes(c: Context, min: Int) = p(c).edit().putInt("keep", min).apply()
    fun keepLoadedMs(c: Context): Long = keepLoadedMinutes(c).let { if (it < 0) Long.MAX_VALUE / 4 else it * 60_000L }
}

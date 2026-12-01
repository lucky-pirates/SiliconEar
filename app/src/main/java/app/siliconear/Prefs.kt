package app.siliconear

import android.content.Context

/**
 * App settings. The default language and translation apply when the calling app doesn't send a
 * language (or sends only the spoken language without [app.siliconear.speech.Extras.TARGET_LANGUAGE]).
 */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("siliconear", Context.MODE_PRIVATE)

    fun activeModel(c: Context): String? = p(c).getString("model", null)
    fun setActiveModel(c: Context, id: String) = p(c).edit().putString("model", id).apply()

    /** Spoken language when the calling app doesn't send one. */
    fun sourceLanguage(c: Context): String = p(c).getString("source", null) ?: "sk"
    fun setSourceLanguage(c: Context, code: String) = p(c).edit().putString("source", code).apply()

    /** Output language; null = same as the spoken language (transcription only, no translation). */
    fun targetLanguage(c: Context): String? = p(c).getString("target", null)
    fun setTargetLanguage(c: Context, code: String?) = p(c).edit().putString("target", code).apply()

    /** Spoken and output language from the settings, adapted to what model [m] can do. */
    fun request(c: Context, m: app.siliconear.model.ModelManifest): app.siliconear.model.SpeechModel.Request =
        (app.siliconear.speech.RequestResolver.resolve(m, null, null, null,
            app.siliconear.speech.RequestResolver.Defaults(sourceLanguage(c), targetLanguage(c), punctuation(c)),
        ) as? app.siliconear.speech.RequestResolver.Result.Ok)?.request
            ?: app.siliconear.model.SpeechModel.Request(m.languages.keys.first())

    /** Corrections after transcription: pairs "recognized → replace with". */
    fun corrections(c: Context): List<Pair<String, String>> = runCatching {
        val a = org.json.JSONArray(p(c).getString("corrections", "[]"))
        List(a.length()) { a.getJSONArray(it).let { x -> x.getString(0) to x.getString(1) } }
    }.getOrDefault(emptyList())
    fun setCorrections(c: Context, list: List<Pair<String, String>>) = p(c).edit()
        .putString("corrections", org.json.JSONArray(list.map { org.json.JSONArray(listOf(it.first, it.second)) }).toString()).apply()

    /** Dictionary: words and phrases to keep in exactly this form. */
    fun dictionary(c: Context): List<String> = runCatching {
        val a = org.json.JSONArray(p(c).getString("dictionary", "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())
    fun setDictionary(c: Context, words: List<String>) = p(c).edit().putString("dictionary", org.json.JSONArray(words).toString()).apply()

    fun fixer(c: Context) = app.siliconear.speech.TextFixer(corrections(c), dictionary(c))

    /** Punctuation and capitals. */
    fun punctuation(c: Context): Boolean = p(c).getBoolean("pnc", true)
    fun setPunctuation(c: Context, on: Boolean) = p(c).edit().putBoolean("pnc", on).apply()

    /** Microphone: [app.siliconear.speech.Microphones.AUTO] or the key of the chosen microphone. */
    fun microphone(c: Context): String = p(c).getString("mic", null) ?: "auto"
    fun setMicrophone(c: Context, key: String) = p(c).edit().putString("mic", key).apply()

    /**
     * After how many ms of silence following speech recording ends (own microphone). An app that sends
     * EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS takes precedence.
     */
    fun silenceMs(c: Context): Long = p(c).getLong("silence", 2_000L)
    fun setSilenceMs(c: Context, ms: Long) = p(c).edit().putLong("silence", ms).apply()

    /** Voice keyboard: switch back to the previous keyboard after inserting the text. */
    fun imeReturn(c: Context): Boolean = p(c).getBoolean("imeReturn", true)
    fun setImeReturn(c: Context, on: Boolean) = p(c).edit().putBoolean("imeReturn", on).apply()

    /** How long to keep the model in memory after the last transcription (min). 0 = release at once, -1 = always. */
    /** Troubleshooting log on until (epoch ms, see [AppLog]). */
    fun logUntil(c: Context): Long = p(c).getLong("logUntil", 0L)
    fun setLogUntil(c: Context, until: Long) = p(c).edit().putLong("logUntil", until).apply()

    fun keepLoadedMinutes(c: Context): Int = p(c).getInt("keep", 15)
    fun setKeepLoadedMinutes(c: Context, min: Int) = p(c).edit().putInt("keep", min).apply()
    fun keepLoadedMs(c: Context): Long = keepLoadedMinutes(c).let { if (it < 0) Long.MAX_VALUE / 4 else it * 60_000L }
}

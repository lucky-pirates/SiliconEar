package app.siliconear.model

import java.util.Locale

/** Languages: BCP-47 tags from calling apps (`sk-SK`, `cs`, `en_US`) to model codes and display names. */
object Languages {
    /** The model detects the spoken language itself. */
    const val AUTO = "auto"

    /** ISO 639-1 language code from a BCP-47 tag or the old underscore form; null = empty. */
    fun code(tag: String?): String? {
        val t = tag?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
        val lang = Locale.forLanguageTag(t).language.ifEmpty { t.substringBefore('-').lowercase() }
        // Locale maps some codes to old forms (he → iw, id → in).
        return when (lang) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; else -> lang }
    }

    /** BCP-47 tag for a model language (with a region, as apps usually expect: sk → sk-SK). */
    fun tag(code: String): String = REGION[code]?.let { "$code-$it" } ?: code

    /** Language name in [inLocale], capitalised. */
    fun name(code: String, inLocale: Locale = Locale.getDefault()): String =
        if (code == AUTO) (if (inLocale.language == "sk") "Automaticky" else "Automatic") else Locale.forLanguageTag(code).getDisplayLanguage(inLocale).replaceFirstChar { it.titlecase(inLocale) }.ifEmpty { code }

    /** Language name inside a sentence: lower case except in English ("z jazyka angličtina", "from English"). */
    fun nameInSentence(code: String, inLocale: Locale = Locale.getDefault()): String =
        name(code, inLocale).let { n -> if (inLocale.language == "en") n else n.replaceFirstChar { it.lowercase(inLocale) } }

    /**
     * The language actually used: the first of [requested] (e.g. EXTRA_LANGUAGE) the model knows,
     * otherwise [fallback] if the model knows it, otherwise null (unsupported language).
     */
    fun resolve(requested: List<String?>, fallback: String?, model: ModelManifest): String? {
        for (r in requested) {
            val c = code(r) ?: continue
            return c.takeIf { it in model.languages }
        }
        return fallback?.takeIf { it in model.languages }
    }

    private val REGION = mapOf(
        "bg" to "BG", "hr" to "HR", "cs" to "CZ", "da" to "DK", "nl" to "NL", "en" to "US", "et" to "EE",
        "fi" to "FI", "fr" to "FR", "de" to "DE", "el" to "GR", "hu" to "HU", "it" to "IT", "lv" to "LV",
        "lt" to "LT", "mt" to "MT", "pl" to "PL", "pt" to "PT", "ro" to "RO", "ru" to "RU", "sk" to "SK",
        "sl" to "SI", "es" to "ES", "sv" to "SE", "uk" to "UA",
    )
}

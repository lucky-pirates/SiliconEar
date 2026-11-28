package app.siliconear.model

import java.util.Locale

/** Jazyky: preklad značiek BCP-47 od volajúcich appiek (`sk-SK`, `cs`, `en_US`) na kódy modelu a názvy. */
object Languages {
    /** Jazyk reči rozpozná model sám. */
    const val AUTO = "auto"

    /** Kód jazyka ISO 639-1 zo značky BCP-47 alebo starého tvaru s podčiarkovníkom; null = prázdne. */
    fun code(tag: String?): String? {
        val t = tag?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
        val lang = Locale.forLanguageTag(t).language.ifEmpty { t.substringBefore('-').lowercase() }
        // Locale niektoré kódy prekladá na staré tvary (he → iw, id → in).
        return when (lang) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; else -> lang }
    }

    /** Značka BCP-47 pre jazyk modelu (s krajinou, ako ju appky zvyčajne čakajú: sk → sk-SK). */
    fun tag(code: String): String = REGION[code]?.let { "$code-$it" } ?: code

    /** Názov jazyka v jazyku [inLocale], s veľkým začiatočným písmenom. */
    fun name(code: String, inLocale: Locale = Locale.getDefault()): String =
        if (code == AUTO) (if (inLocale.language == "sk") "Automaticky" else "Automatic") else Locale.forLanguageTag(code).getDisplayLanguage(inLocale).replaceFirstChar { it.titlecase(inLocale) }.ifEmpty { code }

    /**
     * Jazyk, ktorý sa naozaj použije: prvý z [requested] (napr. EXTRA_LANGUAGE), ktorý model pozná,
     * inak [fallback], ak ho model pozná, inak null (jazyk nepodporovaný).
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

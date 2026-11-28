package app.siliconear.model

import org.json.JSONObject

/**
 * Popis modelu (`model.json` v priečinku modelu; tie isté súbory budú neskôr v repozitári modelov).
 * Appka podľa neho vie, ktoré súbory model potrebuje, na ktorom čipe beží, aké jazyky pozná
 * a ako sa mu zadá jazyk. Kód modelu ([engine]) je v appke, model je len dáta.
 */
data class ModelManifest(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    /** Implementácia v appke, ktorá model spúšťa (napr. „canary-v2“). */
    val engine: String,
    /** Čipy, pre ktoré sú modely skompilované (`Build.SOC_MODEL`); prázdne = akýkoľvek telefón. */
    val soc: List<String>,
    /** Kde model beží: „npu“ (skompilovaný pre [soc]) alebo „cpu“ (akýkoľvek arm64 telefón). */
    val accelerator: String,
    /** Či treba zadať jazyk reči, či ho model vie rozpoznať sám, alebo ho rozpoznáva vždy. */
    val languageMode: LanguageMode,
    val license: String,
    val attribution: String,
    val sampleRate: Int,
    /** Najdlhší úsek zvuku, ktorý model prepíše naraz. */
    val maxSamples: Int,
    /** Úsek sa strihá najskôr po toľkých vzorkách (null = podľa appky, 6 s). */
    val minPieceSamples: Int? = null,
    val files: List<ModelFile>,
    /** Kód jazyka ISO 639-1 → hodnota pre model (pri Canary ID tokenu). */
    val languages: Map<String, Int>,
    /** Preklad cez jeden jazyk (Canary: z angličtiny do všetkých a zo všetkých do angličtiny); null = bez prekladu. */
    val translationPivot: String?,
    /** Preklad len do týchto jazykov (Whisper: do angličtiny). */
    val translationInto: List<String>,
    /** Nastavenia pre [engine] (pri Canary výzva a tokeny). */
    val engineConfig: JSONObject,
    val raw: String,
) {
    enum class LanguageMode {
        /** Jazyk reči treba zadať (Canary). */
        REQUIRED,
        /** Jazyk sa dá zadať, alebo ho model rozpozná sám (Whisper). */
        OPTIONAL,
        /** Model jazyk vždy rozpozná sám, zadať sa nedá (Parakeet). */
        AUTO,
    }

    val canDetectLanguage get() = languageMode != LanguageMode.REQUIRED

    data class ModelFile(val role: String, val name: String, val size: Long, val sha256: String, val url: String?)

    val totalSize: Long get() = files.sumOf { it.size }

    fun file(role: String): ModelFile = files.first { it.role == role }

    /**
     * Do ktorých jazykov vie model výstup z [source] (prvý je vždy [source] = len prepis).
     * [source] môže byť [Languages.AUTO], ak model jazyk rozpozná sám.
     */
    fun targets(source: String): List<String> {
        if (source == Languages.AUTO) {
            if (!canDetectLanguage) return emptyList()
            return listOf(source) + translationInto.filter { it in languages }
        }
        if (source !in languages) return emptyList()
        if (translationInto.isNotEmpty()) return listOf(source) + translationInto.filter { it != source && it in languages }
        val pivot = translationPivot?.takeIf { it in languages } ?: return listOf(source)
        val others = if (source == pivot) languages.keys.filter { it != source }.sorted() else listOf(pivot)
        return listOf(source) + others
    }

    fun supports(source: String, target: String) = target in targets(source)

    /** Čo ponúknuť ako jazyk reči: „automaticky“ (ak model vie rozpoznať jazyk) a jeho jazyky. */
    fun sourceChoices(): List<String> =
        (if (canDetectLanguage) listOf(Languages.AUTO) else emptyList()) +
            (if (languageMode == LanguageMode.AUTO) emptyList() else languages.keys.sortedBy { Languages.name(it) })

    companion object {
        const val FILE = "model.json"
        const val FORMAT = 1

        /** Text v jazyku telefónu: buď reťazec, alebo objekt {"en": …, "sk": …} (inak angličtina). */
        private fun localized(o: JSONObject, key: String): String {
            val m = o.optJSONObject(key) ?: return o.optString(key)
            return m.optString(java.util.Locale.getDefault().language).ifEmpty { m.optString("en") }
        }

        fun parse(json: String): ModelManifest {
            val o = JSONObject(json)
            val format = o.optInt("format", 1)
            require(format <= FORMAT) { "model vyžaduje novšiu verziu appky (formát $format)" }
            val files = o.getJSONArray("files").let { a ->
                List(a.length()) { i ->
                    val f = a.getJSONObject(i)
                    val name = f.getString("name")
                    require(name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != "..") { "neplatný názov súboru: $name" }
                    ModelFile(f.getString("role"), name, f.getLong("size"), f.getString("sha256").lowercase(), f.optString("url").ifBlank { null })
                }
            }
            val langs = o.getJSONObject("languages").let { l -> l.keys().asSequence().associateWith { l.getInt(it) } }
            val id = o.getString("id")
            require(Regex("[a-z0-9][a-z0-9._-]{0,63}").matches(id)) { "neplatné id modelu: $id" }
            return ModelManifest(
                id = id,
                name = o.getString("name"),
                description = localized(o, "description"),
                version = o.optString("version", "1"),
                engine = o.getString("engine"),
                soc = o.optJSONArray("soc")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
                accelerator = o.optString("accelerator", "npu"),
                languageMode = when (o.optString("languageMode")) {
                    "optional" -> LanguageMode.OPTIONAL
                    "auto" -> LanguageMode.AUTO
                    else -> LanguageMode.REQUIRED
                },
                license = o.optString("license"),
                attribution = o.optString("attribution"),
                sampleRate = o.optInt("sampleRate", 16_000),
                maxSamples = o.getInt("maxSamples"),
                minPieceSamples = o.optInt("minPieceSamples", 0).takeIf { it > 0 },
                files = files,
                languages = langs,
                translationPivot = o.optJSONObject("translation")?.optString("pivot")?.ifBlank { null },
                translationInto = o.optJSONObject("translation")?.optJSONArray("into")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
                engineConfig = o.optJSONObject(o.getString("engine").substringBefore('-')) ?: JSONObject(),
                raw = json,
            )
        }
    }
}

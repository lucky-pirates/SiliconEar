package app.siliconear.model

import org.json.JSONObject

/**
 * Model description (`model.json` in the model folder and in the model repository).
 * It tells the app which files the model needs, which chip it runs on, which languages it knows
 * and how the language is passed to it. The model's code ([engine]) is in the app; a model is just data.
 */
data class ModelManifest(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    /** The implementation in the app that runs the model (e.g. "canary-v2"). */
    val engine: String,
    /** Chips the models are compiled for (`Build.SOC_MODEL`); empty = any phone. */
    val soc: List<String>,
    /** Where the model runs: "npu" (compiled for [soc]) or "cpu" (any arm64 phone). */
    val accelerator: String,
    /** Whether the spoken language must be given, can be detected by the model, or is always detected. */
    val languageMode: LanguageMode,
    val license: String,
    val attribution: String,
    val sampleRate: Int,
    /** The longest piece of audio the model transcribes at once. */
    val maxSamples: Int,
    /** A piece is cut no earlier than after this many samples (null = app default, 6 s). */
    val minPieceSamples: Int? = null,
    val files: List<ModelFile>,
    /** ISO 639-1 language code → value for the model (for Canary the token id). */
    val languages: Map<String, Int>,
    /** Translation through one language (Canary: from English into all and from all into English); null = none. */
    val translationPivot: String?,
    /** Translation only into these languages (Whisper: into English). */
    val translationInto: List<String>,
    /** Settings for the [engine] (for Canary the prompt and tokens). */
    val engineConfig: JSONObject,
    val raw: String,
) {
    enum class LanguageMode {
        /** The spoken language must be given (Canary). */
        REQUIRED,
        /** The language can be given, or the model detects it (Whisper). */
        OPTIONAL,
        /** The model always detects the language itself; it can't be given (Parakeet). */
        AUTO,
    }

    val canDetectLanguage get() = languageMode != LanguageMode.REQUIRED

    /** A model file; [accelerator] ("npu"/"cpu") lets one model run parts on the TPU and parts on the CPU. */
    data class ModelFile(
        val role: String, val name: String, val size: Long, val sha256: String, val url: String?,
        val accelerator: String? = null,
    )

    val totalSize: Long get() = files.sumOf { it.size }

    fun file(role: String): ModelFile = files.first { it.role == role }

    /**
     * Which output languages the model supports for [source] (the first is always [source] = transcription).
     * [source] may be [Languages.AUTO] when the model detects the language.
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

    /** What to offer as the spoken language: "automatic" (if the model detects languages) and its languages. */
    fun sourceChoices(): List<String> =
        (if (canDetectLanguage) listOf(Languages.AUTO) else emptyList()) +
            (if (languageMode == LanguageMode.AUTO) emptyList() else languages.keys.sortedBy { Languages.name(it) })

    companion object {
        const val FILE = "model.json"
        const val FORMAT = 1

        /** Text in the phone's language: a string, or an object {"en": …, "sk": …} (falls back to English). */
        private fun localized(o: JSONObject, key: String): String {
            val m = o.optJSONObject(key) ?: return o.optString(key)
            return m.optString(java.util.Locale.getDefault().language).ifEmpty { m.optString("en") }
        }

        fun parse(json: String): ModelManifest {
            val o = JSONObject(json)
            val format = o.optInt("format", 1)
            require(format <= FORMAT) { "model needs a newer app version (format $format)" }
            val files = o.getJSONArray("files").let { a ->
                List(a.length()) { i ->
                    val f = a.getJSONObject(i)
                    val name = f.getString("name")
                    require(name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != "..") { "invalid file name: $name" }
                    ModelFile(f.getString("role"), name, f.getLong("size"), f.getString("sha256").lowercase(), f.optString("url").ifBlank { null },
                        f.optString("accelerator").ifBlank { null })
                }
            }
            val langs = o.getJSONObject("languages").let { l -> l.keys().asSequence().associateWith { l.getInt(it) } }
            val id = o.getString("id")
            require(Regex("[a-z0-9][a-z0-9._-]{0,63}").matches(id)) { "invalid model id: $id" }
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

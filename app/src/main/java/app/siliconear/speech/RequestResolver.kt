package app.siliconear.speech

import app.siliconear.model.Languages
import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel

/**
 * What a transcription request is made of: the calling app's extras take precedence over the settings.
 *
 * - The app sends the spoken language (EXTRA_LANGUAGE): it is used; the output is the same unless it sends
 *   [Extras.TARGET_LANGUAGE] (translation from the settings doesn't apply to its request).
 * - The app sends no language: spoken and output language follow SiliconEar's settings.
 * - A language or translation the model can't do is an error (the app doesn't silently get another language).
 *
 * No Android dependency.
 */
object RequestResolver {
    data class Defaults(val source: String, val target: String?, val punctuation: Boolean)

    sealed interface Result {
        data class Ok(val request: SpeechModel.Request) : Result
        data class Unsupported(val message: String) : Result
    }

    fun resolve(
        model: ModelManifest,
        language: String?,
        targetLanguage: String?,
        punctuation: Boolean?,
        defaults: Defaults,
        deviceLanguage: String = java.util.Locale.getDefault().language,
    ): Result {
        val asked = Languages.code(language)?.takeIf { it != Languages.AUTO }
        if (asked != null && asked !in model.languages) return Result.Unsupported("${model.name} doesn't know language $language")
        val source = when {
            // The model always detects the language (Parakeet): a given language only checks that it is known.
            model.languageMode == ModelManifest.LanguageMode.AUTO -> Languages.AUTO
            asked != null -> asked
            defaults.source == Languages.AUTO && model.canDetectLanguage -> Languages.AUTO
            defaults.source in model.languages -> defaults.source
            model.canDetectLanguage -> Languages.AUTO
            // The model needs a language and the setting doesn't fit: the phone's language, else the first the model knows.
            deviceLanguage in model.languages -> deviceLanguage
            else -> model.languages.keys.firstOrNull() ?: return Result.Unsupported("model has no languages")
        }
        val askedTarget = Languages.code(targetLanguage)
        val target = when {
            askedTarget != null -> askedTarget.takeIf { it == source || model.supports(source, it) }
                ?: return Result.Unsupported("${model.name} can't translate $source → $askedTarget")
            asked != null -> source
            else -> defaults.target?.takeIf { model.supports(source, it) } ?: source
        }
        return Result.Ok(SpeechModel.Request(source, target, punctuation ?: defaults.punctuation))
    }
}

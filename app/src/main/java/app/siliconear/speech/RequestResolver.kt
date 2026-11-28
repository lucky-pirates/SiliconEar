package app.siliconear.speech

import app.siliconear.model.Languages
import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel

/**
 * Z čoho sa skladá požiadavka na prepis: extras volajúcej appky majú prednosť pred nastaveniami.
 *
 * - Appka pošle jazyk reči (EXTRA_LANGUAGE): použije sa; výstup je rovnaký, ak nepošle
 *   [Extras.TARGET_LANGUAGE] (preklad z nastavení sa na jej požiadavku nevzťahuje).
 * - Appka jazyk nepošle: jazyk reči aj výstup podľa nastavení SiliconEar.
 * - Jazyk alebo preklad, ktorý model nevie, je chyba (appka nedostane potichu iný jazyk).
 *
 * Bez závislosti na Androide.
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
        if (asked != null && asked !in model.languages) return Result.Unsupported("${model.name} nepozná jazyk $language")
        val source = when {
            // Model jazyk vždy rozpozná sám (Parakeet): zadaný jazyk len overí, že ho pozná.
            model.languageMode == ModelManifest.LanguageMode.AUTO -> Languages.AUTO
            asked != null -> asked
            defaults.source == Languages.AUTO && model.canDetectLanguage -> Languages.AUTO
            defaults.source in model.languages -> defaults.source
            model.canDetectLanguage -> Languages.AUTO
            // Model potrebuje jazyk a nastavenie nesedí: jazyk telefónu, inak prvý, ktorý model vie.
            deviceLanguage in model.languages -> deviceLanguage
            else -> model.languages.keys.firstOrNull() ?: return Result.Unsupported("model nemá jazyky")
        }
        val askedTarget = Languages.code(targetLanguage)
        val target = when {
            askedTarget != null -> askedTarget.takeIf { it == source || model.supports(source, it) }
                ?: return Result.Unsupported("${model.name} nevie preložiť $source → $askedTarget")
            asked != null -> source
            else -> defaults.target?.takeIf { model.supports(source, it) } ?: source
        }
        return Result.Ok(SpeechModel.Request(source, target, punctuation ?: defaults.punctuation))
    }
}

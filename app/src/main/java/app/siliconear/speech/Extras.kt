package app.siliconear.speech

/**
 * SiliconEar's own Intent extras for `SpeechRecognizer.startListening` or
 * `ACTION_RECOGNIZE_SPEECH`, beyond the standard ones in `RecognizerIntent`.
 *
 * The spoken language is the standard `RecognizerIntent.EXTRA_LANGUAGE` (BCP-47, e.g. "sk-SK");
 * without it, the language from SiliconEar's settings applies.
 */
object Extras {
    private const val P = "app.siliconear.extra."

    /**
     * Output language (BCP-47). Different from the spoken language = translation, if the model supports it
     * (Canary: from English into all languages and from all into English). Without it: same as spoken.
     */
    const val TARGET_LANGUAGE = P + "TARGET_LANGUAGE"

    /** Boolean: punctuation and capitals (default from the settings, which default to on). */
    const val PUNCTUATION = P + "PUNCTUATION"

    /** String: model id when several are installed (without it, the active model from the settings). */
    const val MODEL = P + "MODEL"

    /** In the results Bundle: the language the text is in (BCP-47). */
    const val RESULT_LANGUAGE = P + "RESULT_LANGUAGE"
}

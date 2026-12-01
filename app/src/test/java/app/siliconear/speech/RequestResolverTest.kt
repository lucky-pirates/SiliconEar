package app.siliconear.speech

import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RequestResolverTest {

    private val canary = ModelManifest.parse(File("src/main/assets/models/canary-1b-v2-g5.json").readText())
    private val prefs = RequestResolver.Defaults(source = "sk", target = "en", punctuation = true)

    private fun ok(language: String?, target: String? = null, pnc: Boolean? = null) =
        (RequestResolver.resolve(canary, language, target, pnc, prefs) as RequestResolver.Result.Ok).request

    @Test
    fun noLanguageUsesSettingsIncludingTranslation() {
        assertEquals(SpeechModel.Request("sk", "en", true), ok(null))
    }

    @Test
    fun callerLanguageMeansPlainTranscription() {
        assertEquals(SpeechModel.Request("cs", "cs", true), ok("cs-CZ"))
    }

    @Test
    fun callerCanAskForTranslationAndPunctuation() {
        assertEquals(SpeechModel.Request("en", "de", false), ok("en-US", "de-DE", false))
    }

    @Test
    fun unsupportedLanguageOrPairIsAnError() {
        assertTrue(RequestResolver.resolve(canary, "ja-JP", null, null, prefs) is RequestResolver.Result.Unsupported)
        assertTrue(RequestResolver.resolve(canary, "sk-SK", "de", null, prefs) is RequestResolver.Result.Unsupported)
    }

    @Test
    fun settingsTranslationThatModelCannotDoFallsBackToTranscription() {
        val r = RequestResolver.resolve(canary, null, null, null, prefs.copy(target = "de"))
        assertEquals(SpeechModel.Request("sk", "sk", true), (r as RequestResolver.Result.Ok).request)
    }
}

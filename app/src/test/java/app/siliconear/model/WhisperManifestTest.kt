package app.siliconear.model

import app.siliconear.speech.RequestResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WhisperManifestTest {
    private val whisper = ModelManifest.parse(File("src/main/assets/models/whisper-base-cpu.json").readText())
    private val canary = ModelManifest.parse(File("src/main/assets/models/canary-1b-v2-g5.json").readText())
    private fun ok(m: ModelManifest, lang: String?, target: String? = null, d: RequestResolver.Defaults) =
        (RequestResolver.resolve(m, lang, target, null, d, deviceLanguage = "sk") as RequestResolver.Result.Ok).request

    @Test
    fun whisperIsCpuWithAutoLanguageAndTranslationIntoEnglish() {
        assertEquals("cpu", whisper.accelerator)
        assertEquals(ModelManifest.LanguageMode.OPTIONAL, whisper.languageMode)
        assertEquals(99, whisper.languages.size)
        assertEquals(listOf("sk", "en"), whisper.targets("sk"))
        assertEquals(listOf("en"), whisper.targets("en"))
        assertEquals(listOf(Languages.AUTO, "en"), whisper.targets(Languages.AUTO))
        assertEquals(Languages.AUTO, whisper.sourceChoices().first())
        assertTrue(canary.targets(Languages.AUTO).isEmpty())
        assertTrue(Languages.AUTO !in canary.sourceChoices())
    }

    @Test
    fun autoSettingFallsBackForModelThatNeedsLanguage() {
        val auto = RequestResolver.Defaults(Languages.AUTO, null, true)
        assertEquals(Languages.AUTO, ok(whisper, null, d = auto).source)
        // Canary can't detect the language: the phone's language
        assertEquals("sk", ok(canary, null, d = auto).source)
        // the app gives a language: used for Whisper too
        assertEquals("de", ok(whisper, "de-DE", d = auto).source)
        // translation into English with automatic language
        assertEquals("en", ok(whisper, null, "en", d = auto).target)
    }
}

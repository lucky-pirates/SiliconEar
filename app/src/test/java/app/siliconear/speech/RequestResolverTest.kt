package app.siliconear.speech

import app.siliconear.model.ModelManifest
import app.siliconear.model.SpeechModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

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

    @Test
    fun resamplerKeepsDurationAndShape() {
        val from = 48_000
        val input = FloatArray(from) { sin(2 * PI * 440 * it / from).toFloat() } // 1 s
        val out = ArrayList<Float>()
        val r = Resampler(from, 16_000)
        // in chunks of different lengths, like from a pipe
        var i = 0
        for (n in generateSequence(317) { (it * 7) % 1000 + 1 }) {
            if (i >= input.size) break
            val len = minOf(n, input.size - i)
            r.process(input.copyOfRange(i, i + len), len) { out += it }
            i += len
        }
        assertTrue("length ${out.size}", abs(out.size - 16_000) <= 2)
        for (k in 100 until 15_900 step 97) {
            val expected = sin(2 * PI * 440 * k / 16_000.0).toFloat()
            assertTrue("sample $k: ${out[k]} vs $expected", abs(out[k] - expected) < 0.02f)
        }
    }
}

package app.siliconear.model

import app.siliconear.canary.CanaryPrompt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModelManifestTest {

    private val canary = ModelManifest.parse(File("src/main/assets/models/canary-1b-v2-g5.json").readText())

    @Test
    fun canaryManifestParses() {
        assertEquals("canary-v2", canary.engine)
        assertEquals(25, canary.languages.size)
        assertEquals(6, canary.files.size)
        assertEquals(159_840, canary.maxSamples)
        assertEquals(listOf("Tensor G5"), canary.soc)
    }

    @Test
    fun promptMatchesTranscriptionProcessor() {
        // CanaryProcessor.apply_transcription_request(source_language="sk") in Transformers
        assertArrayEquals(intArrayOf(7, 4, 16, 167, 167, 5, 9, 11, 13), CanaryPrompt.build(canary, SpeechModel.Request("sk")))
        assertArrayEquals(intArrayOf(7, 4, 16, 167, 64, 6, 9, 11, 13), CanaryPrompt.build(canary, SpeechModel.Request("sk", "en", punctuation = false)))
    }

    @Test
    fun translationOnlyThroughEnglish() {
        assertEquals(listOf("sk", "en"), canary.targets("sk"))
        assertEquals(25, canary.targets("en").size)
        assertEquals("en", canary.targets("en").first())
        assertTrue(canary.supports("en", "de"))
        assertFalse(canary.supports("sk", "de"))
        assertEquals(emptyList<String>(), canary.targets("ja"))
    }

    @Test
    fun languageTagsResolve() {
        assertEquals("sk", Languages.code("sk-SK"))
        assertEquals("cs", Languages.code("cs_CZ"))
        assertEquals("he", Languages.code("iw"))
        assertNull(Languages.code(" "))
        assertEquals("sk-SK", Languages.tag("sk"))
        // The first requested language decides; unsupported = null (the app gets a language error).
        assertEquals("de", Languages.resolve(listOf("de-AT"), "sk", canary))
        assertNull(Languages.resolve(listOf("ja-JP"), "sk", canary))
        assertEquals("sk", Languages.resolve(listOf(null), "sk", canary))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPathInFileName() {
        ModelManifest.parse(canary.raw.replace("\"encoder.tflite\"", "\"../encoder.tflite\""))
    }
}

package app.siliconear.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class WhisperTurboManifestTest {
    private val turbo = ModelManifest.parse(File("src/main/assets/models/whisper-large-v3-turbo-g5.json").readText())

    @Test
    fun encoderAndCrossOnTpuStepOnCpu() {
        assertEquals("npu", turbo.accelerator)
        assertEquals(listOf("Tensor G5"), turbo.soc)
        assertEquals("npu", turbo.file("encoder").accelerator)
        assertEquals("npu", turbo.file("cross").accelerator)
        assertEquals("cpu", turbo.file("step").accelerator)
        assertNull(turbo.file("vocab").accelerator)
    }

    @Test
    fun turboTranscribesOnlyWithoutTranslation() {
        assertEquals(listOf(Languages.AUTO), turbo.targets(Languages.AUTO))
        assertEquals(listOf("sk"), turbo.targets("sk"))
        assertEquals(ModelManifest.LanguageMode.OPTIONAL, turbo.languageMode)
    }
}

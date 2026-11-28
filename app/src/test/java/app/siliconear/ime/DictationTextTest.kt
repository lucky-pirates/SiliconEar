package app.siliconear.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class DictationTextTest {
    private fun p(before: String?, text: String) = DictationText.prepare(before, text)

    @Test
    fun emptyFieldKeepsText() {
        assertEquals("Ahoj, ako sa máš?", p(null, "Ahoj, ako sa máš?"))
        assertEquals("Ahoj.", p("", " Ahoj. "))
    }

    @Test
    fun afterSentenceAddsSpaceKeepsCapital() {
        assertEquals(" Ďalšia veta.", p("Prvá veta.", "Ďalšia veta."))
        assertEquals("Ďalšia veta.", p("Prvá veta. ", "Ďalšia veta."))
        assertEquals("Nový riadok.", p("Prvý\n", "Nový riadok."))
    }

    @Test
    fun midSentenceLowersFirstLetter() {
        assertEquals(" povedal som to.", p("Včera", "Povedal som to."))
        assertEquals("a potom", p("Jablká, hrušky, ", "A potom"))
    }

    @Test
    fun keepsAcronymsAndEnglishI() {
        assertEquals(" NATO zasadalo.", p("Včera", "NATO zasadalo."))
        assertEquals(" I think so.", p("Well,", "I think so."))
    }

    @Test
    fun noSpaceAfterOpeningBracketOrQuote() {
        assertEquals("teda áno)", p("Hovoril (", "Teda áno)"))
        assertEquals("ahoj", p("Napísal „", "Ahoj"))
    }

    @Test
    fun blankTranscriptInsertsNothing() {
        assertEquals("", p("Text", "  "))
    }
}

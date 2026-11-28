package app.siliconear.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class TextFixerTest {

    @Test
    fun correctionsReplaceWholeWordsAndKeepSentenceCapital() {
        val f = TextFixer(corrections = listOf("pýtam psa" to "pýtam sa", "hermes oid" to "Hermesoid", "kava" to "káva"))
        assertEquals("Kto si? Pýtam sa, poznáš odpoveď?", f.apply("Kto si? Pýtam psa, poznáš odpoveď?"))
        assertEquals("Spusti Hermesoid.", f.apply("Spusti hermes oid."))
        // celé slová: „kava“ v „kavarne“ ostane
        assertEquals("Káva v kavarne.", f.apply("Kava v kavarne."))
    }

    @Test
    fun dictionaryFixesNearMissesIncludingSplitWords() {
        val f = TextFixer(dictionary = listOf("SiliconEar", "Droneboard", "Tensor"))
        assertEquals("Otvor SiliconEar a Droneboard.", f.apply("Otvor silicon ear a drone board."))
        assertEquals("Appka SiliconEar beží.", f.apply("Appka Silikon Ear beží."))
        assertEquals("Čip Tensor G5.", f.apply("Čip tensor G5."))
    }

    @Test
    fun dictionaryLeavesDifferentWordsAlone() {
        val f = TextFixer(dictionary = listOf("Tensor", "Hermesoid"))
        // „tenor“ je iné slovo: krátke položky sa opravujú len pri rozdiele v diakritike či veľkosti písmen
        assertEquals("Spieva tenor.", f.apply("Spieva tenor."))
        // dlhšia položka: jeden preklep sa opraví
        assertEquals("Spusti Hermesoid.", f.apply("Spusti Hermezoid."))
        assertEquals("Hermes je boh.", f.apply("Hermes je boh."))
        assertEquals("", f.apply(""))
    }

    @Test
    fun distanceCountsTranspositions() {
        assertEquals(1, TextFixer.distance("tensor", "tesnor"))
        assertEquals(2, TextFixer.distance("abc", "cba"))
        assertEquals("silikonear", TextFixer.norm("Silikón Ear").replace(" ", ""))
    }
}

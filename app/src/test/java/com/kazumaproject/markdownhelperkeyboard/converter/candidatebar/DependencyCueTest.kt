package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DependencyCueTest {
    @Before fun setUp() {
        DependencyCue.load("# t\n機械\t動\t41\n実家\t帰省\t89\n実家\t寄生\t69\n".byteInputStream())
        DependencyCue.weight = 0.25
    }
    @After fun tearDown() { DependencyCue.data = null }

    private val r = listOf("この", "きかい", "は", "うごか", "ない")

    @Test fun pairsSkipNounPhrasesAndStopAtKana() {
        val n = DependencyCue.data!!.nouns
        assertEquals(setOf("機械\t動"), DependencyCue.pairs(listOf("この", "機械", "は", "もう", "動か", "ない"), n))
        assertEquals(setOf("実家\t帰省"), DependencyCue.pairs(listOf("実家", "に", "昨日", "帰省", "し", "た"), n))
        assertEquals(emptySet<String>(), DependencyCue.pairs(listOf("機械", "が", "ある", "けど", "動か", "ない"), n))
    }

    @Test fun promotesSameReadingKanjiVariantWithinMargin() {
        val toks = listOf(listOf("この", "機会", "は", "動か", "ない"), listOf("この", "機械", "は", "動か", "ない"))
        val sc = doubleArrayOf(10.0, 9.5)
        assertEquals(1, DependencyCue.promote(toks, listOf(r, r), sc))
        assertTrue(sc[1] > sc[0])
    }

    @Test fun leavesLargeGapAlone() {
        val toks = listOf(listOf("この", "機会", "は", "動か", "ない"), listOf("この", "機械", "は", "動か", "ない"))
        val sc = doubleArrayOf(12.0, 9.5)
        assertEquals(-1, DependencyCue.promote(toks, listOf(r, r), sc))
    }

    @Test fun ignoresDifferentSegmentationAndKanaVariants() {
        assertFalse(DependencyCue.eligible(listOf("この", "機会", "は"), listOf("この", "きかい", "は"), listOf("この", "きかい", "は"), listOf("この", "きかい", "は")))
        assertFalse(DependencyCue.eligible(listOf("この", "機会", "は"), listOf("この", "きかい", "は"), listOf("子", "の機械", "は"), listOf("こ", "のきかい", "は")))
        assertTrue(DependencyCue.eligible(listOf("この", "機会", "は"), listOf("この", "きかい", "は"), listOf("この", "機械", "は"), listOf("この", "きかい", "は")))
        val toks = listOf(listOf("この", "機会", "は", "動か", "ない"), listOf("この", "きかい", "は", "動か", "ない"))
        assertEquals(-1, DependencyCue.promote(toks, listOf(r, r), doubleArrayOf(10.0, 9.99)))
    }
}

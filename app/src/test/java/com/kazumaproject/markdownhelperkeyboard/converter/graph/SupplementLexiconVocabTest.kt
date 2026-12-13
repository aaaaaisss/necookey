package com.kazumaproject.markdownhelperkeyboard.converter.graph

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SupplementLexicon の語彙 1 回目（vocab1213）: knob で出し入れでき、読みはひらがな・重複が無い。 */
class SupplementLexiconVocabTest {
    @After
    fun tearDown() {
        SupplementLexicon.vocab1213 = true
    }

    @Test
    fun knobAddsAndRemovesWords() {
        SupplementLexicon.vocab1213 = true
        assertTrue(SupplementLexicon.at("ねとげばっかり", 0).any { it.tango == "ネトゲ" })
        assertTrue(SupplementLexicon.at("ゆうせきはいぐうしゃ", 0).any { it.tango == "有責" })
        SupplementLexicon.vocab1213 = false
        assertFalse(SupplementLexicon.at("ねとげばっかり", 0).any { it.tango == "ネトゲ" })
        // 他の追加語（knob entries1213）は vocab1213 と無関係
        assertTrue(SupplementLexicon.at("たせき", 0).any { it.tango == "他責" })
    }

    @Test
    fun entriesAreHiraganaAndUnique() {
        val all = SupplementLexicon.ENTRIES + SupplementLexicon.ENTRIES_1213 + SupplementLexicon.ENTRIES_VOCAB_1213
        assertEquals(all.size, all.map { it.yomi to it.tango }.toSet().size)
        for (e in SupplementLexicon.ENTRIES_VOCAB_1213) {
            assertTrue(e.yomi, e.yomi.all { it in 'ぁ'..'ゖ' || it == 'ー' })
        }
    }
}

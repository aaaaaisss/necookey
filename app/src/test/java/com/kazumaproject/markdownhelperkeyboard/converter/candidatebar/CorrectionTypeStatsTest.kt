package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionTypeStatsTest {
    @Test
    fun summaryContainsNoText() {
        val entries = listOf(
            CorrectionLog.Entry(1L, "よみあ", "表記A", "表記B", CorrectionLog.KIND_CANDIDATE, false, cap = "empty"),
            CorrectionLog.Entry(2L, "よみい", "漢字", "かな", CorrectionLog.KIND_KANA, true, scr = "画面の文"),
        )
        val s = CorrectionTypeStats.summarize(entries)
        assertTrue(s.contains("entries=2"))
        assertTrue(s.contains("ctx_missing: n=1"))
        assertTrue(s.contains("cap_empty: n=1"))
        assertTrue(!s.contains("よみあ") && !s.contains("表記A") && !s.contains("画面の文"))
    }
}

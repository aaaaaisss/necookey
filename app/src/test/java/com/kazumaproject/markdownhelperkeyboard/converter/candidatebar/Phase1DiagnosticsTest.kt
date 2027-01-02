package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertTrue
import java.io.File
import java.nio.file.Files
import org.junit.Test

class Phase1DiagnosticsTest {
    @Test
    fun disabledByDefaultAndAggregatesWithoutText() {
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        Phase1Diagnostics.recordS9Ms(10)
        assertTrue(Phase1Diagnostics.summary().contains("s9 n=0"))

        Phase1Diagnostics.enabled = true
        try {
            Phase1Diagnostics.recordScreen(
                StructuredScreenContext.ScreenQuality(2, 1, 1, 0, 0.25, 0.8)
            )
            Phase1Diagnostics.recordDecisions(
                listOf(
                    S9Discriminator.ShadowDecision(
                        0, 2, "古典", "AI", 0.9, false,
                        ProtectedSegments.Decision.AUTO_ADOPT,
                        classicalRecordKnown = true, s9RecordKnown = true,
                    ),
                    S9Discriminator.ShadowDecision(
                        2, 4, "辞書", "別", 0.9, true,
                        ProtectedSegments.Decision.KEEP_CLASSICAL,
                        protectedBy = setOf("history"),
                    ),
                )
            )
            Phase1Diagnostics.recordProtectionCheck(2, mapOf("history" to 1, "user_dictionary" to 1))
            Phase1Diagnostics.recordProtectionCheck(0, emptyMap())
            Phase1Diagnostics.recordS9Ms(12)
            Phase1Diagnostics.recordPause(80, topChanged = false)
            Phase1Diagnostics.recordAcceptance(Phase1Diagnostics.Provenance.S9_AUTO, true)
            val s = Phase1Diagnostics.summary()
            assertTrue(s.contains("partner_rate=1.000"))
            assertTrue(s.contains("protected_rate=0.500"))
            assertTrue(s.contains("classical_known_rate=0.500"))
            assertTrue(s.contains("protection: checks=2 runs_with_protected=1 spans=2"))
            assertTrue(s.contains("user_dictionary=1"))
            assertTrue(s.contains("protected_by:"))
            assertTrue(s.contains("history=1"))
            assertTrue(s.contains("acceptance[S9_AUTO]: accepted=1"))
            assertTrue(!s.contains("古典"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun writeToSavesNumbersOnlyAndOnlyWhenEnabled() {
        val dir = Files.createTempDirectory("phase1").toFile()
        val file = File(dir, Phase1Diagnostics.FILE_NAME)
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        Phase1Diagnostics.writeTo(file, 123L)
        assertTrue(!file.exists())

        Phase1Diagnostics.enabled = true
        try {
            Phase1Diagnostics.recordS9Ms(12)
            Phase1Diagnostics.writeTo(file, 456L)
            val text = file.readText()
            assertTrue(text.contains("epoch_ms=456"))
            assertTrue(text.contains("s9 n=1"))
            assertTrue(text.contains("partner_rate="))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
            dir.deleteRecursively()
        }
    }

    @Test
    fun teacherLabelsLinkedToProbBucketAndOutcome() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            fun decision(prob: Double, spanMargin: Double?) = S9Discriminator.ShadowDecision(
                0, 2, "古典", "AI", prob, false,
                ProtectedSegments.Decision.AUTO_ADOPT,
                margin = 800.0, spanMargin = spanMargin,
            )
            // 受け入れ→確定
            Phase1Diagnostics.beginTeacher("よみ", listOf(decision(0.9, 900.0)), setOf(0 to 2))
            // 同じ読み・同じ範囲の再計算では二重に数えない
            Phase1Diagnostics.beginTeacher("よみ", listOf(decision(0.9, 900.0)), setOf(0 to 2))
            Phase1Diagnostics.noteTeacherPick(0, 2, "AI", "AI", "古典")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 2, "AI")))
            // 受け入れてから戻す→確定 (spanMargins未充填)
            Phase1Diagnostics.beginTeacher("よみ2", listOf(decision(0.55, null)), setOf(0 to 2))
            Phase1Diagnostics.noteTeacherPick(0, 2, "AI", "AI", "古典")
            Phase1Diagnostics.noteTeacherPick(0, 2, "古典", null, "古典")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 2, "古典")))
            // 無視して古典で確定＋明示選択カウンタ
            Phase1Diagnostics.beginTeacher("よみ3", listOf(decision(0.4, 700.0)), setOf(0 to 2))
            Phase1Diagnostics.noteTeacherExplicitClassical(0, 2)
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 2, "古典")))
            // 次文が来たら未確定は abandoned。保護区間は表示されず pending にならない。
            Phase1Diagnostics.beginTeacher("かきく", listOf(decision(0.9, 900.0)), setOf(0 to 2))
            val protectedDecision = S9Discriminator.ShadowDecision(
                0, 2, "辞書", "別", 0.9, true,
                ProtectedSegments.Decision.KEEP_CLASSICAL, margin = 800.0,
            )
            Phase1Diagnostics.beginTeacher("さしす", listOf(protectedDecision), emptySet())
            val s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher: shown=4 pending=0 explicit_classical=1"))
            assertTrue(s, s.contains("teacher_all: n=4 accepted=1 auto_kept=0 reverted=1 classical_kept=1 passive_classical=0 passive_s9=0 other=0 abandoned=1 explicit_rate=0.333"))
            assertTrue(s, s.contains("teacher_p[0.8-1.0): n=2 accepted=1"))
            assertTrue(s, s.contains("teacher_p[0.5-0.6): n=1 accepted=0 auto_kept=0 reverted=1"))
            assertTrue(s, s.contains("teacher_span_margin[present]: n=3 accepted=1"))
            assertTrue(s, s.contains("teacher_span_margin[absent]: n=1 accepted=0 auto_kept=0 reverted=1"))
            assertTrue(s, s.contains("teacher_margin[500-1000): n=4"))
            assertTrue(s, s.contains("acceptance[S9_MARK]: accepted=1 rejected=2"))
            assertTrue(!s.contains("古典") && !s.contains("よみ"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun correctionTapsSecondsAndLowerVisibleAreNumbersOnly() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            Phase1Diagnostics.noteCorrectionAction(
                "よみ", Phase1Diagnostics.CorrectionAction.CHIP_SELECT, 1_000L)
            Phase1Diagnostics.noteCorrectionAction(
                "よみ", Phase1Diagnostics.CorrectionAction.BOUNDARY, 1_500L)
            Phase1Diagnostics.noteCorrectionAction(
                "よみ", Phase1Diagnostics.CorrectionAction.CANDIDATE_PICK, 2_500L)
            Phase1Diagnostics.finishCorrection("よみ", edited = true, route = "external_end", nowMs = 4_000L)
            // 触ったが直さず送った分は edited と分ける（許容したとは数えない）。
            Phase1Diagnostics.noteCorrectionAction(
                "つぎ", Phase1Diagnostics.CorrectionAction.CHIP_SELECT, 5_000L)
            Phase1Diagnostics.finishCorrection("つぎ", edited = false, route = "enter", nowMs = 5_500L)
            Phase1Diagnostics.recordLowerVisible(6, 40)
            Phase1Diagnostics.recordLowerVisible(5, 12)
            val s = Phase1Diagnostics.summary()
            assertTrue(s.contains("correction: sessions=2 edited=1 unedited=1 abandoned=0"))
            assertTrue(s.contains("boundary_sessions=1"))
            assertTrue(s.contains("taps_avg=3.00"))
            assertTrue(s.contains("seconds_avg=3.00"))
            assertTrue(s.contains("active_seconds_avg=1.50"))
            assertTrue(s.contains("boundary=1"))
            assertTrue(s.contains("correction_lower_visible: samples=2 visible_avg=5.50"))
            assertTrue(!s.contains("よみ"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun teacherImplicitRoutesAndReadingGuard() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            fun decision() = S9Discriminator.ShadowDecision(
                0, 2, "古典", "AI", 0.9, false,
                ProtectedSegments.Decision.AUTO_ADOPT, margin = 800.0,
            )
            // 未確定のまま送信（external_end）: 印をまたぐ区間の表記を繋いで照合する。
            Phase1Diagnostics.beginTeacher("よみ", listOf(decision()), setOf(0 to 2))
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 1, "A"), Triple(1, 2, "I")),
                reading = "よみ", implicitRoute = "external_end",
            )
            // 別の読みの確定では前文を数えず abandoned にする。
            Phase1Diagnostics.beginTeacher("よみ2", listOf(decision()), setOf(0 to 2))
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 2, "AI")), reading = "べつのよみ", implicitRoute = "enter",
            )
            // かな確定も読みが違うものは other にしない。
            Phase1Diagnostics.beginTeacher("よみ3", listOf(decision()), setOf(0 to 2))
            Phase1Diagnostics.resolveTeacherOther(reading = "べつのよみ")
            val s = Phase1Diagnostics.summary()
            assertTrue(s.contains("teacher_all: n=3 accepted=0 auto_kept=0 reverted=0 classical_kept=0 passive_classical=0 passive_s9=1"))
            assertTrue(s.contains("other=0 abandoned=2"))
            assertTrue(s.contains("teacher_implicit: external_end=1"))
            assertTrue(!s.contains("teacher_implicit: enter"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun keystrokeLatencyBucketsStaleAndSkipAreNumbersOnly() {
        // オフの間は記録しない
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        Phase1Diagnostics.recordKeystrokeLatency(5, predictionMs = 10, conversionMs = 20)
        Phase1Diagnostics.recordKeystrokeStale(5)
        assertTrue(Phase1Diagnostics.summary().contains("keystroke_ms: len<=8 pred_n=0"))
        assertTrue(Phase1Diagnostics.summary().contains("stale=0"))

        Phase1Diagnostics.enabled = true
        try {
            // バケット境界: 8 / 9・16 / 17・32 / 33
            Phase1Diagnostics.recordKeystrokeLatency(8, predictionMs = 10, conversionMs = 20)
            Phase1Diagnostics.recordKeystrokeLatency(9, predictionMs = 11)
            Phase1Diagnostics.recordKeystrokeLatency(16, predictionMs = 13)
            Phase1Diagnostics.recordKeystrokeLatency(17, predictionMs = 17)
            Phase1Diagnostics.recordKeystrokeLatency(32, predictionMs = 32)
            Phase1Diagnostics.recordKeystrokeLatency(
                33, predictionMs = 33, predictionEngineSkipped = true)
            Phase1Diagnostics.recordKeystrokeStale(8)
            Phase1Diagnostics.recordKeystrokeStale(40)
            Phase1Diagnostics.recordKeystrokeStale(40)
            // 不正な値は数えない
            Phase1Diagnostics.recordKeystrokeLatency(0, predictionMs = 5)
            Phase1Diagnostics.recordKeystrokeLatency(5, predictionMs = -1)
            val s = Phase1Diagnostics.summary()
            assertTrue(s.contains(
                "len<=8 pred_n=1 pred_p50=10 pred_p95=10 pred_skip=0 " +
                    "conv_n=1 conv_p50=20 conv_p95=20 rerank_n=0 rerank_p50=-1 rerank_p95=-1 stale=1"))
            assertTrue(s.contains("len9-16 pred_n=2 pred_p50=11"))
            assertTrue(s.contains("len17-32 pred_n=2 pred_p50=17"))
            assertTrue(s.contains(
                "len33+ pred_n=1 pred_p50=33 pred_p95=33 pred_skip=1 " +
                    "conv_n=0 conv_p50=-1 conv_p95=-1 rerank_n=0 rerank_p50=-1 rerank_p95=-1 stale=2"))
            // サンプル上限（MAX_SAMPLES=512）を超えて溜めない
            Phase1Diagnostics.reset()
            repeat(600) { Phase1Diagnostics.recordKeystrokeLatency(5, predictionMs = 1) }
            assertTrue(Phase1Diagnostics.summary().contains("len<=8 pred_n=512"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun teacherSurvivesReadingExtensionUntilSend() {
        // 実機 95/98 abandoned の再現と修正: 印は文の途中の接頭で付き、続きを
        // 打って読みが伸びてから未確定のまま送信されるのが通常の打ち方。
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            fun decision(start: Int, end: Int, classical: String, s9: String) =
                S9Discriminator.ShadowDecision(
                    start, end, classical, s9, 0.9, false,
                    ProtectedSegments.Decision.AUTO_ADOPT, margin = 1500.0,
                )
            // 接頭で印 → 続きを打って同じ範囲に付き直し（shown は二重に数えない）
            // → さらに伸びて新しい範囲にも印 → 未確定のまま送信（external_end）。
            Phase1Diagnostics.beginTeacher(
                "なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.beginTeacher(
                "なおすつもり", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.beginTeacher(
                "なおすつもりだった",
                listOf(
                    decision(0, 3, "直す", "治す"),
                    decision(3, 6, "積もり", "つもり"),
                ),
                setOf(0 to 3, 3 to 6),
            )
            var s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher: shown=2 pending=2"))
            assertTrue(s, s.contains("abandoned=0"))
            // 区切りが合体していても最終表記で切り分ける。触らずに送った件は
            // どちらも許容範囲なので passive に分け、明示選択と混ぜない。
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 6, "直すつもり"), Triple(6, 9, "だった")),
                reading = "なおすつもりだった", implicitRoute = "external_end",
            )
            s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains(
                "teacher_all: n=2 accepted=0 auto_kept=0 reverted=0 classical_kept=0 passive_classical=1 passive_s9=1 other=0 abandoned=0"))
            assertTrue(s, s.contains("teacher_implicit: external_end=2"))

            // 付き直しが無くても、確定読みが印の読みの続きなら照合する。
            Phase1Diagnostics.beginTeacher(
                "なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 3, "治す"), Triple(3, 5, "予定")),
                reading = "なおすよてい", implicitRoute = "enter",
            )
            s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher_all: n=3 accepted=0 auto_kept=0 reverted=0 classical_kept=0 passive_classical=1 passive_s9=2"))
            assertTrue(s, s.contains("abandoned=0"))
            assertTrue(s, s.contains("enter=1"))

            // 印より後ろの編集では保ち、印の中の編集では abandoned（理由つき）。
            Phase1Diagnostics.beginTeacher(
                "なおすか", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.beginTeacher(
                "なおすき", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 3, "直す"), Triple(3, 4, "き")),
                reading = "なおすき",
            )
            Phase1Diagnostics.beginTeacher(
                "なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.beginTeacher(
                "なかす", listOf(decision(0, 3, "泣かす", "鳴かす")), setOf(0 to 3))
            s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher: shown=6 pending=1"))
            assertTrue(s, s.contains("abandoned=1"))
            assertTrue(s, s.contains("teacher_abandoned_by: reading_edited=1"))
            assertTrue(!s.contains("なおす") && !s.contains("直す"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun teacherAutoAppliedRevertsCountAsRevertedAndOtherIsBrokenDown() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            fun decision(start: Int, end: Int, classical: String, s9: String) =
                S9Discriminator.ShadowDecision(
                    start, end, classical, s9, 0.9, false,
                    ProtectedSegments.Decision.AUTO_ADOPT, margin = 1500.0,
                )
            // 表示された印が自動直しされ、利用者がチップで古典に戻した → REVERTED（従来は CLASSICAL_KEPT）。
            Phase1Diagnostics.beginTeacher("なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.noteTeacherAutoApplied("なおす", 0, 3, "replace", 5000.0, "直す", "治す")
            Phase1Diagnostics.noteTeacherPick(0, 3, "直す", null, "直す")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "直す")), reading = "なおす")
            var s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher_all: n=1 accepted=0 auto_kept=0 reverted=1 classical_kept=0"))
            assertTrue(s, s.contains("teacher_auto_replace[5000-6000]: n=1 accepted=0 auto_kept=0 reverted=1"))
            assertTrue(s, s.contains("revert_rate=1.000"))

            // 印の無い自動直し（自動だけの pending）: 確定時に古典表記なら REVERTED、従来の表には混ぜない。
            Phase1Diagnostics.noteTeacherAutoApplied("きしゃ", 0, 3, "replace", 12000.0, "汽車", "記者")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "汽車")), reading = "きしゃ")
            // そのまま確定 → AUTO_KEPT（弱い受け入れ）。
            Phase1Diagnostics.noteTeacherAutoApplied("きしゃ", 0, 3, "replace", 12000.0, "汽車", "記者")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "記者")), reading = "きしゃ")
            // S9 自身の取り下げは戻しに数えない。
            Phase1Diagnostics.noteTeacherAutoApplied("きしゃ", 0, 3, "pin", 4500.0, "汽車", "記者")
            Phase1Diagnostics.noteTeacherAutoWithdrawn(0, 3)
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "汽車")), reading = "きしゃ")
            s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("teacher_all: n=1 "))
            assertTrue(s, s.contains("teacher_auto_replace[10000-20000]: n=2 accepted=0 auto_kept=1 reverted=1"))
            assertTrue(s, s.contains("teacher_auto_withdrawn: 1"))
            assertTrue(s, !s.contains("teacher_auto_pin"))

            // OTHER の内訳: 第三の表記を選んだ・範囲ちょうどでどちらでもない・区切りが変わってどちらも含まない・かな確定。
            Phase1Diagnostics.beginTeacher("なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.noteTeacherPick(0, 3, "なおす", "治す", "直す")
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "なおす")), reading = "なおす")
            Phase1Diagnostics.beginTeacher("なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 3, "なほす")), reading = "なおす")
            Phase1Diagnostics.beginTeacher("なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.beginTeacher("なおすよ", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.resolveTeacherOnCommit(listOf(Triple(0, 4, "な押すよ")), reading = "なおすよ")
            Phase1Diagnostics.beginTeacher("なおす", listOf(decision(0, 3, "直す", "治す")), setOf(0 to 3))
            Phase1Diagnostics.resolveTeacherOther(reading = "なおす")
            s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains(
                "teacher_other_by: exact_neither=1 kana_commit=1 pick_other=1 split_neither_third+ext=1"))
            assertTrue(!s.contains("なおす") && !s.contains("直す") && !s.contains("記者"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun shadowStagesResolveAgainstFinalSurface() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            Phase1Diagnostics.noteShadowStages(
                "きしゃ", listOf("lattice" to "汽車", "sumirelm" to "記者", "disc" to "記者"),
            )
            Phase1Diagnostics.resolveShadowOnCommit("きしゃ", "記者")
            Phase1Diagnostics.noteShadowStages("べつ", listOf("lattice" to "別"))
            Phase1Diagnostics.resolveShadowOnCommit("ちがう", "違う")
            val s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("shadow_stage[lattice]: n=1 win=0 win_rate=0.000 changed_from_prev=0"))
            assertTrue(s, s.contains("shadow_stage[sumirelm]: n=1 win=1 win_rate=1.000 changed_from_prev=1"))
            assertTrue(s, s.contains("shadow_stage[disc]: n=1 win=1 win_rate=1.000 changed_from_prev=0"))
            assertTrue(s, s.contains("shadow_abandoned: 1"))
            assertTrue(!s.contains("記者"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun zeroQueryNgramShownAndPickedAreNumbersOnly() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            Phase1Diagnostics.recordZeroQueryShown(total = 6, ngram = 3)
            Phase1Diagnostics.recordZeroQueryShown(total = 4, ngram = 0)
            Phase1Diagnostics.recordZeroQueryPicked(ngram = true)
            Phase1Diagnostics.recordZeroQueryPicked(ngram = false)
            val s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains(
                "zq_successor: lists=2 items=10 ngram_lists=1 ngram_items=3 ngram_picked=1 other_picked=1 ngram_pick_rate=1.000"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }

    @Test
    fun predictionBoundaryAndChipEffortAreNumbersOnly() {
        Phase1Diagnostics.enabled = true
        Phase1Diagnostics.reset()
        try {
            // 予測: 表示→打鍵継続で superseded、表示→選択、表示→当たっていたが未選択
            Phase1Diagnostics.notePredictionShown(
                "こないだすー",
                listOf(
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.TAIL_DICT, "スーパー", "こないだスーパー"),
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.CHIP_LAYER, "寿司", "こないだ寿司"),
                ),
            )
            // 同じ読み・同じ集合の再表示は数えない
            Phase1Diagnostics.notePredictionShown(
                "こないだすー",
                listOf(
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.TAIL_DICT, "スーパー", "こないだスーパー"),
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.CHIP_LAYER, "寿司", "こないだ寿司"),
                ),
            )
            Phase1Diagnostics.notePredictionShown(
                "こないだすーぱ",
                listOf(
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.TAIL_DICT, "スーパー", "こないだスーパー"),
                ),
            )
            Phase1Diagnostics.notePredictionPicked("スーパー", "こないだスーパー")
            // スクロール先（1画面目に入っていない）予測は shown に数えず、
            // 選ばれたら picked_beyond_visible に分ける
            Phase1Diagnostics.notePredictionShown(
                "あい",
                listOf(
                    Phase1Diagnostics.PredItem(
                        Phase1Diagnostics.PredSource.ENGINE, "愛", "愛", visible = false),
                ),
            )
            Phase1Diagnostics.notePredictionPicked("愛", "愛")
            // 下段が替わって予測が表示されなくなったら前のリストを閉じるだけ
            Phase1Diagnostics.notePredictionShown("あい", emptyList())
            // 区切り学習: 結合が適用され、確定まで維持された
            Phase1Diagnostics.noteBoundaryApplied("s9は", addCuts = setOf(2), removeCuts = setOf(1))
            // 読みが伸びて同じ区切りが再適用されても二重に数えない
            Phase1Diagnostics.noteBoundaryApplied("s9はね", addCuts = setOf(2), removeCuts = setOf(1))
            Phase1Diagnostics.noteChipEffortPick(position = 1, isS9 = true)
            Phase1Diagnostics.noteChipEffortMarkTap(chipIndex = 0)
            Phase1Diagnostics.resolveTeacherOnCommit(
                listOf(Triple(0, 2, "s9"), Triple(2, 3, "は"), Triple(3, 4, "ね")),
                reading = "s9はね",
            )
            val s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains(
                "prediction[tail_dict]: lists=2 shown=2 picked=1 pick_rate=0.500 " +
                    "picked_beyond_visible=0 hit_not_picked=0 superseded=1 abandoned=0"))
            assertTrue(s, s.contains(
                "prediction[chip_layer]: lists=1 shown=1 picked=0 pick_rate=0.000 " +
                    "picked_beyond_visible=0 hit_not_picked=0 superseded=1 abandoned=0"))
            assertTrue(s, s.contains(
                "prediction[engine]: lists=1 shown=0 picked=0 pick_rate=n/a " +
                    "picked_beyond_visible=1"))
            // judge_auto は結果内訳がゼロでも常に出る
            assertTrue(s, s.contains(
                "judge_auto: runs=0 over_line=0 target_unsure=0 rejected=0 applied=0"))
            assertTrue(s, s.contains(
                "boundary_learn: applied=1 join=1 split=1 kept=1 kept_rate=1.000 " +
                    "reedited=0 abandoned=0 pending=0"))
            assertTrue(s, s.contains("chip_effort[all]: n=1 pos0=0 pos1=1"))
            assertTrue(s, s.contains("chip_effort[s9]: n=2 pos0=1 pos1=1"))
            assertTrue(s, s.contains("chip_effort[mark_tap]: n=1 pos0=1"))
            assertTrue(!s.contains("スーパー"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }
}

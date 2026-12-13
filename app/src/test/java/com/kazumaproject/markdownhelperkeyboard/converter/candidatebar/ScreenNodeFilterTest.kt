package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenNodeFilter.Kind
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenNodeFilter.Node
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenNodeFilterTest {
    @Test
    fun uiWordsAndButtonsAreDropped() {
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("コピー", clickable = true)))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("共有")))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("ファイルを添付", fromDescription = true)))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("サイドバーを開く")))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("12:34")))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("決定", className = "android.widget.Button")))
        assertEquals(Kind.UI, ScreenNodeFilter.kindOf(Node("もっと", clickable = true)))
    }

    @Test
    fun bodyAndNamesAreKept() {
        assertEquals(Kind.BODY, ScreenNodeFilter.kindOf(Node("来週の入試の日程を確認しておいてください。")))
        assertEquals(Kind.BODY, ScreenNodeFilter.kindOf(Node("きょうはねむいかも")))
        assertEquals(Kind.BODY, ScreenNodeFilter.kindOf(Node("お知らせ", heading = true)))
        // クリックできる短いラベルでも漢字を含めば残す（会話の相手の名前）
        assertEquals(Kind.LABEL, ScreenNodeFilter.kindOf(Node("中野", clickable = true)))
        assertEquals(Kind.LABEL, ScreenNodeFilter.kindOf(Node("山田花子")))
        assertEquals(Kind.LABEL, ScreenNodeFilter.kindOf(Node("ミホリン", clickable = true)))
        // クリックできる短いひらがなの吹き出し（4 字以上）は残す（2026-12-13）
        assertEquals(Kind.LABEL, ScreenNodeFilter.kindOf(Node("どこがきもい", clickable = true)))
        assertEquals(Kind.LABEL, ScreenNodeFilter.kindOf(Node("わかった", clickable = true)))
        // 長い本文はクリックできても本文（メッセージの吹き出し）
        assertEquals(Kind.BODY, ScreenNodeFilter.kindOf(Node("明日の集合は駅前の広場で十時です", clickable = true)))
    }

    @Test
    fun selectDropsUiDedupesAndKeepsNewestBodyWithinBudget() {
        val nodes = listOf(
            Node("一つ目の古い本文のメッセージです。"),
            Node("コピー", clickable = true),
            Node("二つ目の新しい本文のメッセージです。"),
            Node("コピー", clickable = true),
            Node("田中", clickable = true),
            Node("送信", clickable = true, fromDescription = true),
            Node("中野のプロフィール", clickable = true, fromDescription = true),
        )
        assertEquals(
            listOf("一つ目の古い本文のメッセージです。", "二つ目の新しい本文のメッセージです。", "田中", "中野"),
            ScreenNodeFilter.select(nodes, 1000),
        )
        // 収まらないときは本文を優先し、新しい（下の）ものを残す
        assertEquals(listOf("二つ目の新しい本文のメッセージです。"), ScreenNodeFilter.select(nodes, 18))
    }

    @Test
    fun joinedLogTextApproximation() {
        val kept = ScreenNodeFilter.select(ScreenNodeFilter.nodesOfJoined("本文の続きがここにあります。 コピー 共有 送信 メッセージを送信 7:12"), 1000)
        assertEquals(listOf("本文の続きがここにあります。"), kept)
    }
}

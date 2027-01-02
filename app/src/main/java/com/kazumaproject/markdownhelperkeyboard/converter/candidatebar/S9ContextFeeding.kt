package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * S9 への文脈の渡し方（2026-12-29、影評価 tools/eval_hark/s9_feeding_shadow.py の配線）。
 *
 * 実機はこれまで left=入力欄左文脈のみで、画面の相手文は S9 へ渡っていなかった
 * （判別器素性と表記同調だけが画面を見ていた）。影評価では左+画面で重み付き +29、
 * 文脈なし -42 と、文脈の有無が最大の因子だった。手がかりの後ろに無関係文・UI が
 * あると大きく悪化する（手がかり+UI 重-44）ので、渡すのは話者分離・UI除去済みの
 * 相手本文だけを、入力欄左文脈の前に置いて末尾側へ寄せる形にする。
 * 相手文の後ろに UI・自分の文・古典 draft・読みかなは置かない（draft 錨付けと
 * 読みかな混入は影評価で悪化・崩壊を確認済み）。
 *
 * 既定オン（設定 [PREF_PARTNER_CONTEXT]、pref_main.xml と読み出し側の既定値が正。2027-01-02監査C1でコメントを実態に合わせた）。オフの間は従来どおり入力欄左文脈だけ。
 * ゲート分割（[PREF_CONTEXT_GATE]、既定オフ）も別スイッチで、オンのときだけ
 * 印の margin 下限を文脈の強さで分ける（強い文脈 th1000、文脈なし th2000級。
 * 下段繰り上げ [AiMarks.suggestionsFrom] は従来どおり判別器 p≥0.3 で不変）。
 */
object S9ContextFeeding {
    const val PREF_PARTNER_CONTEXT = "necookey_s9_partner_context"
    const val PREF_CONTEXT_GATE = "necookey_s9_context_gate"

    /**
     * 文脈ありのときだけ S9 の表記を出力に採る（2026-12-29、Hark、既定オフ）。
     * 影評価で文脈あり（最小対、左+画面）は S9 の方が強く、文脈なし（big）は弱かったため、
     * 相手文が渡った（[Strength.STRONG_PARTNER]）文で、印ゲートを通り、さらに
     * 判別器 p ≥ [AUTO_ADOPT_MIN_PROB] か文全体 margin ≥ [AUTO_ADOPT_MIN_MARGIN] の区間だけ
     * チップの表記を S9 に替える（元の表記はチップ候補の 2 番目、印タップ受け入れと同じ形）。
     */
    const val PREF_AUTO_ADOPT = "necookey_s9_auto_adopt"
    const val AUTO_ADOPT_MIN_PROB = 0.75
    const val AUTO_ADOPT_MIN_MARGIN = 2000.0

    /** 自動採用してよい印か（純粋関数、テスト用に分ける）。 */
    fun shouldAutoAdopt(strength: Strength, sentenceMargin: Double, prob: Double?): Boolean =
        strength == Strength.STRONG_PARTNER &&
            ((prob != null && prob >= AUTO_ADOPT_MIN_PROB) || sentenceMargin >= AUTO_ADOPT_MIN_MARGIN)

    /** S9Engine.mark が左文脈を takeLast する上限。組み立て側でもここに収める。 */
    const val MAX_LEFT_CHARS = 80

    /** 相手判定がこの確信以上の本文だけ渡す（ScreenQuality.partnerStrong と同じ境）。 */
    const val MIN_PARTNER_CONFIDENCE = 0.65

    /** 直近の相手本文を最大何件まで渡すか（古い話題の混入を抑える）。 */
    const val MAX_PARTNER_MESSAGES = 3

    /** 入力欄左文脈のために最低限残す字数（読みに一番近い文脈を押し出さない）。 */
    const val EDITOR_RESERVE_CHARS = 40

    /** ゲート分割オン時の印 margin 下限（影評価の検証 th1000 / th2000 に対応）。 */
    const val STRONG_MIN_MARGIN = 1000.0
    const val NO_CONTEXT_MIN_MARGIN = 2000.0

    enum class Strength { STRONG_PARTNER, EDITOR_ONLY, NONE }

    data class Feeding(
        /** S9 へ渡す左文脈（相手文＋入力欄左文脈、[MAX_LEFT_CHARS] 以内）。 */
        val leftContext: String,
        val strength: Strength,
        /** 実際に渡した相手本文の件数・字数（診断は数字だけ使う）。 */
        val partnerMessages: Int,
        val partnerChars: Int,
        /** 印ゲートの margin 下限。ゲート分割オフなら従来の [AiMarks.DEFAULT_MIN_MARGIN]。 */
        val minMargin: Double,
    ) {
        val hasContext: Boolean get() = strength != Strength.NONE
    }

    /**
     * 左文脈を組み立てる。
     *
     * - [partnerEnabled] が真のときだけ、[snapshots] から相手本文
     *   （role=MESSAGE、side=PARTNER、確信 [MIN_PARTNER_CONFIDENCE] 以上）を
     *   直近 [MAX_PARTNER_MESSAGES] 件まで取り、時系列順に並べて
     *   [editorLeft] の前に置く。自分の文・UI・ラベル・見出し・弱い相手判定・
     *   不明（引用含む）は入れない。
     * - 全体は [MAX_LEFT_CHARS] 以内。入力欄左文脈は末尾に最大
     *   [EDITOR_RESERVE_CHARS] 字を確保し、相手文は残りの予算に
     *   新しいものから詰める（1件が長ければその末尾側を残す）。
     * - 改行等の空白は空白1つに潰す（影評価も空白化前提）。相手文と
     *   入力欄左文脈の境目で文が繋がってしまう場合だけ「。」を挟む。
     */
    fun build(
        editorLeft: String,
        snapshots: List<ScreenNodeSnapshot>,
        partnerEnabled: Boolean,
        contextGateEnabled: Boolean,
    ): Feeding {
        val editor = normalize(editorLeft)
        val editorTail = editor.takeLast(EDITOR_RESERVE_CHARS)
        // 境目の「。」1字分も予算に含める。
        val partnerBudget = (MAX_LEFT_CHARS - editorTail.length - if (editorTail.isEmpty()) 0 else 1)
            .coerceAtLeast(0)

        val partnerTexts = if (partnerEnabled && partnerBudget > 0) {
            selectPartnerTexts(snapshots, editor)
        } else {
            emptyList()
        }
        val (partnerJoined, usedMessages) = fitPartner(partnerTexts, partnerBudget)

        val leftContext = when {
            // 相手文が無いときは従来どおり入力欄左文脈そのまま（S9Engine の takeLast(80) 相当）。
            partnerJoined.isEmpty() -> editorLeft.takeLast(MAX_LEFT_CHARS)
            editorTail.isEmpty() -> partnerJoined
            needsSentenceSeparator(partnerJoined, editorTail) -> "$partnerJoined。$editorTail"
            else -> partnerJoined + editorTail
        }.takeLast(MAX_LEFT_CHARS)

        val strength = when {
            usedMessages > 0 && partnerJoined.isNotEmpty() -> Strength.STRONG_PARTNER
            editorTail.isNotBlank() -> Strength.EDITOR_ONLY
            else -> Strength.NONE
        }
        val minMargin = if (!contextGateEnabled) {
            AiMarks.DEFAULT_MIN_MARGIN
        } else {
            when (strength) {
                // 文脈が強い側は検証 th1000〜文全体寄り、入力欄左文脈のみも同じ帯。
                // 文脈なしは th2000 級まで印を絞り、それ未満は下段繰り上げだけに任せる。
                Strength.STRONG_PARTNER, Strength.EDITOR_ONLY -> STRONG_MIN_MARGIN
                Strength.NONE -> NO_CONTEXT_MIN_MARGIN
            }
        }
        return Feeding(
            leftContext = leftContext,
            strength = strength,
            partnerMessages = usedMessages,
            partnerChars = partnerJoined.length,
            minMargin = minMargin,
        )
    }

    /** 渡す相手本文の候補（時系列順、直近 [MAX_PARTNER_MESSAGES] 件まで、重複除去済み）。 */
    private fun selectPartnerTexts(
        snapshots: List<ScreenNodeSnapshot>,
        editor: String,
    ): List<String> {
        val seen = HashSet<String>()
        val picked = ArrayList<String>()
        // 新しいものから拾い、最後に時系列へ戻す。order は画面の並び（下が新しい想定）。
        val strict = snapshots.filter {
            it.role == ScreenRole.MESSAGE &&
                it.side == ScreenSide.PARTNER &&
                it.sideConfidence >= MIN_PARTNER_CONFIDENCE
        }
        // 2026-12-29 実機「まおが吐いたっていうて」が画面にあるのに渡っていなかった: 話者分離が確信を持てないと
        // 相手本文が 0 件になり、S9 は入力欄だけで判定していた。0 件のときは本文（MESSAGE）を話者を問わず渡す
        // （UI・ラベル・見出しは引き続き入れない）。
        val candidates = (strict.ifEmpty { snapshots.filter { it.role == ScreenRole.MESSAGE } })
            .sortedByDescending { it.order }
        for (snap in candidates) {
            if (picked.size >= MAX_PARTNER_MESSAGES) break
            val text = normalize(snap.text)
            if (text.isEmpty() || !seen.add(text)) continue
            // 入力欄の文そのものが相手として拾われていたら二重に渡さない。
            if (editor.isNotEmpty() && (text == editor || editor.endsWith(text))) continue
            picked += text
        }
        return picked.asReversed()
    }

    /**
     * 相手文を [budget] 字に収める。新しい文を優先し、古い文は入る分だけ前に足す。
     * 最新の1件だけで予算を超える場合はその末尾（返信に近い側）を残す。
     * 返り値は (繋いだ文字列, 使った件数)。区切り「。」の分も予算に含める。
     */
    private fun fitPartner(texts: List<String>, budget: Int): Pair<String, Int> {
        if (texts.isEmpty() || budget <= 0) return "" to 0
        var joined = ""
        var used = 0
        for (text in texts.asReversed()) {
            val piece = when {
                joined.isEmpty() -> text
                needsSentenceSeparator(text, joined) -> "$text。$joined"
                else -> text + joined
            }
            if (piece.length <= budget) {
                joined = piece
                used++
            } else if (used == 0) {
                // 最新の1件が長すぎる: 末尾側だけ残す。
                joined = text.takeLast(budget)
                used = 1
                break
            } else {
                break
            }
        }
        return joined to used
    }

    private fun needsSentenceSeparator(before: String, after: String): Boolean {
        val last = before.lastOrNull() ?: return false
        val first = after.firstOrNull() ?: return false
        if (last in "。！？!?…」』）)・" || last == ' ' || first == ' ') return false
        return true
    }

    private fun normalize(text: String): String =
        text.replace(Regex("\\s+"), " ").trim()
}

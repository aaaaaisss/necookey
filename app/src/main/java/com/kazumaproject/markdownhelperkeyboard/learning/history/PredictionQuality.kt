package com.kazumaproject.markdownhelperkeyboard.learning.history

/**
 * 予測・後続候補の「文の断片」判定（2026-12-29）。純ロジック。
 *
 * 履歴予測は確定した文の途中形（「後続語と」「後続語と予測も」「後続語と予測も下手」や、
 * かな混じりの「これから」「これからしばらくは」「これからしばらくは情報収集」
 * 「これからしばらくは情報収集して煮詰める」）を覚えるため、そのまま出すと助詞で終わる
 * 途中形と、同じ接頭の長さ違いの包含連鎖が下段を占拠する。ここでは表記の形だけから
 * 断片らしさを点数化し、
 *  - 表示側（PredictionRanker / ZeroQuerySuccessorPolicy / UserHistory.predictList）で下げ、
 *    包含連鎖は証拠の強い最良の 1 件に絞る（[collapseContained]。原則は最短の完結形が
 *    先に来て長い途中形が消え、文脈・頻度で長い形が先に来たら短い連鎖員が消える）
 *  - 学習側で途中形を溜めない（助詞を落とした完結した語に直す [trimTrailingParticle]、
 *    直せない断片の全文・途中形は予測に覚えない）
 * の両側で共通に使う。過去に覚えた連鎖も表示側の絞り込みだけで治る。
 *
 * 短いかなだけの表記（「こと」「ありがとうございます」）は対象外: 助詞で終わって見えても
 * 語そのもののことが多く、読みどおりのかな変換を罰しないため。ただし「これから」のような
 * 接続助詞終わりの塊と、かなだけでも接続助詞を内部に持つ長い句（「これからしばらく」）は
 * 連鎖員として数える。「何か」「誰も」「山の手」のような語彙化した形も罰しない。
 * 頻度・直近・文脈・相手表記の証拠が強ければ呼び出し側の加点で上に戻れる大きさに留める。
 */
object PredictionQuality {
    /** これ以上で「文の断片」とみなす（包含の絞り込み・一度きりの除外の境目）。 */
    const val FRAGMENT_THRESHOLD = 1.6

    // 助詞終わり（格助詞・接続）: 「後続語と」「学校に」。
    private const val TRAILING_STRONG = 2.6
    // 「私の」「今日も」「本や」: 断片だが塊として使うこともある。
    private const val TRAILING_MEDIUM = 1.7
    // 「行くか」「行くね」: 文末助詞終わり。
    private const val TRAILING_FINAL = 1.2
    // 「行って」「行けば」: 活用の途中形（連鎖員として数え、途中形のまま学習しない）。
    private const val TRAILING_TE = 1.1
    private const val TRAILING_BA = 1.1
    private const val TRAILING_COMMA = 2.2

    /** 内容語＋助詞＋内容語（「後続語と予測」「学校に行く」）1 か所あたり。 */
    private const val INTERNAL_PARTICLE = 1.1
    private const val INTERNAL_PARTICLE_CAP = 2.2
    /** かな混じりの句の内部の助詞（「…しばらくは情報収集」の「は」）1 か所あたり。 */
    private const val INTERNAL_KANA_PARTICLE = 1.1
    /** かなだけの長い句の内部の接続助詞（「これからしばらく」の「から」）1 か所あたり。 */
    private const val INTERNAL_CONNECTIVE = 1.1
    /** 句の内部のて形（「情報収集して煮詰める」）。 */
    private const val INTERNAL_TE = 0.9
    private const val INTERNAL_COMMA = 0.9
    private const val INTERNAL_PERIOD = 1.2

    /** これより長い表記は文らしいとして少しずつ下げる（「ありがとうございます」は罰しない長さ）。 */
    private const val LONG_SURFACE_CHARS = 10
    private const val LONG_SURFACE_PER_CHAR = 0.18
    private const val LONG_SURFACE_CAP = 1.5

    /** 包含連鎖の員とみなす断片らしさの下限（「これから」1.4、「これからしばらく」1.1）。 */
    const val CHAIN_MIN_PENALTY = 1.0

    /** この長さ以上の句は、短い完結形の後ろでは連鎖の重複として落とす。 */
    private const val PHRASE_MIN_LENGTH = 8

    private val multiCharTrailing = listOf(
        "けれど" to 1.6, "から" to 1.4, "まで" to 1.2, "より" to 1.4,
        "けど" to 1.6, "ので" to 1.6, "のに" to 1.6, "たら" to 1.4,
        "なら" to 1.2, "ても" to 1.4, "でも" to 1.4, "では" to 1.8, "には" to 1.8,
    )

    private const val INTERNAL_PARTICLES = "はがをにでともへ"

    /** かなだけの句の内部で文節の境目になる接続助詞（末尾のものは [multiCharTrailing]）。 */
    private val internalConnectives = listOf("けれど", "から", "けど", "ので", "のに", "たら", "ても", "まで")

    /** 語彙化した挨拶（助詞終わりに見えても罰しない）。 */
    private val lexicalizedKana = setOf("こんにちは", "こんばんは", "さようなら")

    /**
     * 断片らしさ（0 = 完結した語、大きいほど文の途中形）。
     * [forSuccessor] は未入力時の後続候補用: 文節の塊（「予測も」「これから」）は助詞終わりでも
     * そのまま確定できるので末尾の助詞は罰せず、文らしい長さ・内部構造だけ見る。
     */
    fun fragmentPenalty(surface: String, forSuccessor: Boolean = false): Double {
        if (surface.length < 2 || surface in lexicalizedKana) return 0.0
        val hasContent = surface.any { isContent(it) }
        // 短いかなだけの語（「こと」「あした」）は助詞らしく見えても罰しない。
        if (!hasContent && surface.length < 4) return 0.0
        var penalty = 0.0
        if (!forSuccessor) penalty += trailingPenalty(surface, hasContent)
        penalty += internalPenalty(surface, hasContent)
        val commas = surface.dropLast(1).count { it == '、' }
        penalty += minOf(commas * INTERNAL_COMMA, 1.8)
        val periods = surface.dropLast(1).count { it == '。' }
        penalty += minOf(periods * INTERNAL_PERIOD, 2.4)
        if (surface.length > LONG_SURFACE_CHARS) {
            penalty += minOf(
                (surface.length - LONG_SURFACE_CHARS) * LONG_SURFACE_PER_CHAR,
                LONG_SURFACE_CAP,
            )
        }
        return penalty
    }

    fun isFragment(surface: String): Boolean = fragmentPenalty(surface) >= FRAGMENT_THRESHOLD

    /** 包含連鎖の員か（完結した語でなく、句・途中形の側）。長押し一括削除の範囲にも使う。 */
    fun isChainMember(surface: String): Boolean = fragmentPenalty(surface) >= CHAIN_MIN_PENALTY

    private fun internalPenalty(surface: String, hasContent: Boolean): Double {
        if (!hasContent) {
            // かなだけでも、接続助詞を内部に持つ長い形は文節をまたいだ句
            // （「これからしばらく」）。「ありがとうございます」の「が」「と」は数えない。
            if (surface.length < 7) return 0.0
            var internal = 0.0
            for (connective in internalConnectives) {
                var at = surface.indexOf(connective, 1)
                while (at in 1 until surface.length - connective.length) {
                    internal += INTERNAL_CONNECTIVE
                    at = surface.indexOf(connective, at + connective.length)
                }
            }
            return minOf(internal, INTERNAL_PARTICLE_CAP)
        }
        var internal = 0.0
        for (i in 1 until surface.length - 1) {
            val c = surface[i]
            val prev = surface[i - 1]
            val next = surface[i + 1]
            when {
                c in INTERNAL_PARTICLES && isContent(prev) && isContent(next) ->
                    internal += INTERNAL_PARTICLE
                // かな混じりの句の助詞（「…しばらくは情報収集」「私はこれから行く」）。
                // 「お疲れ様です」の「で」のような丁寧形は助詞ではない。
                c in INTERNAL_PARTICLES && surface.length >= 6 &&
                    (isContent(prev) || isContent(next)) &&
                    !isPoliteFormAt(surface, i) ->
                    internal += INTERNAL_KANA_PARTICLE
                // 句の内部のて形（「情報収集して煮詰める」）。
                c == 'て' && surface.length >= PHRASE_MIN_LENGTH && isContent(next) ->
                    internal += INTERNAL_TE
            }
        }
        return minOf(internal, INTERNAL_PARTICLE_CAP)
    }

    /** [i] の「で」が「です・でした・でしょ」の一部か。 */
    private fun isPoliteFormAt(surface: String, i: Int): Boolean =
        surface[i] == 'で' && surface.substring(i).let {
            it.startsWith("です") || it.startsWith("でした") || it.startsWith("でしょ")
        }

    private fun trailingPenalty(surface: String, hasContent: Boolean): Double {
        for ((suffix, value) in multiCharTrailing) {
            if (!surface.endsWith(suffix) || surface.length <= suffix.length) continue
            // 「何でも」は語彙化している。「誰から」のような断片はそのまま罰する。
            if ((suffix == "でも") && surface[surface.length - suffix.length - 1] in "何誰") return 0.0
            // かなだけでは接続助詞終わりの塊（「これから」）だけ数える。
            // 「さようなら」の「なら」のような語彙化した終わりは数えない。
            if (!hasContent && suffix !in listOf("から", "まで", "けど", "ので", "のに")) return 0.0
            return value
        }
        val last = surface.last()
        val prev = surface[surface.length - 2]
        // かなだけの短い形の末尾は語の一部（「あしたは」程度の塊も含め罰しない）。
        // 長い句の助詞終わり（「これからしばらくは」）だけ数える。
        if (!hasContent && surface.length < 7) return 0.0
        return when {
            last in "はがをにでとへ" -> TRAILING_STRONG
            last in "ものや" -> if (prev in "何誰") 0.3 else TRAILING_MEDIUM
            last in "かねよわ" -> if (last == 'か' && prev in "何誰") 0.0 else TRAILING_FINAL
            last == '、' -> TRAILING_COMMA
            last == 'て' -> TRAILING_TE
            last == 'ば' -> TRAILING_BA
            else -> 0.0
        }
    }

    /** 学習側で途中形を覚えてよい断片らしさの上限（内部に助詞のある句は全文でだけ覚える）。 */
    const val PARTIAL_MAX_PENALTY = 1.0

    /**
     * [candidate] が、既に残した [kept] と包含関係にある重複か。順位が先の [kept] が
     * 証拠の強い最良の 1 件で、後ろの連鎖員を落とす:
     *  - 長い候補: 断片（「後続語」に対する「後続語と…」、「これから」に対する
     *    「これからしばらくは情報収集」）と、長い句（「これから」に対する
     *    「これからしばらく」、「情報収集」に対する「情報収集して煮詰める」）を落とす。
     *  - 短い候補: 連鎖員（「…情報収集」に対する「これから」、長い句に対する「後続語と」）を落とす。
     * 完結した語は包含していても落とさない（「予測」/「予測変換」、「学校」/「学校に行く」、
     * 「ありがとう」/「ありがとうございます」。強い文脈で句が上に来ても、完結した語は下に残る）。
     */
    fun isContainedDuplicate(kept: String, candidate: String): Boolean =
        isContainedDuplicate(kept, candidate, fragmentPenalty(candidate))

    private fun isContainedDuplicate(
        kept: String,
        candidate: String,
        candidatePenalty: Double,
    ): Boolean {
        if (kept == candidate) return true
        return when {
            candidate.length > kept.length && candidate.startsWith(kept) ->
                candidatePenalty >= FRAGMENT_THRESHOLD ||
                    (candidate.length >= PHRASE_MIN_LENGTH &&
                        candidatePenalty >= CHAIN_MIN_PENALTY &&
                        candidate.length - kept.length >= 3)
            candidate.length < kept.length && kept.startsWith(candidate) ->
                candidatePenalty >= CHAIN_MIN_PENALTY
            else -> false
        }
    }

    /**
     * 順位の高い順に並んだ候補から、包含連鎖を最良の 1 件に絞る。
     * [exempt] の候補（ユーザー辞書の明示登録）は落とさず、他の候補も落とさない
     * （同じ表記の重複だけは落とす）。
     */
    fun <T> collapseContained(
        ranked: List<T>,
        exempt: (T) -> Boolean = { false },
        textOf: (T) -> String,
    ): List<T> {
        if (ranked.size < 2) return ranked
        val kept = ArrayList<T>(ranked.size)
        val keptTexts = ArrayList<String>(ranked.size)
        val keptExempt = ArrayList<Boolean>(ranked.size)
        for (candidate in ranked) {
            val text = textOf(candidate)
            if (text in keptTexts) continue
            val penalty = fragmentPenalty(text)
            val isExempt = exempt(candidate)
            val duplicate = !isExempt && keptTexts.indices.any { i ->
                !keptExempt[i] && isContainedDuplicate(keptTexts[i], text, penalty)
            }
            if (duplicate) continue
            kept += candidate
            keptTexts += text
            keptExempt += isExempt
        }
        return kept
    }

    private val trimSuffixes = listOf(
        "けれど", "から", "まで", "より", "けど", "ので", "のに", "たら", "なら",
        "では", "には", "ても", "でも", "は", "が", "を", "に", "で", "と", "も",
        "へ", "や", "の", "ね", "よ", "、", "。",
    )

    /**
     * 途中形の末尾の助詞・句読点を読みごと落として完結した語にする
     * （「こうぞくごと/後続語と」→「こうぞくご/後続語」）。落とせなければ null。
     * 「何も→何」のような語彙化した形、「読んで→読ん」のような活用の途中は落とさない。
     */
    fun trimTrailingParticle(reading: String, surface: String): Pair<String, String>? {
        var r = reading
        var s = surface
        var trimmed = false
        while (true) {
            val suffix = trimSuffixes.firstOrNull {
                s.length > it.length && r.length > it.length && s.endsWith(it) && r.endsWith(it)
            } ?: break
            val before = s[s.length - suffix.length - 1]
            // 「何も」「誰でも」は語そのもの。
            if ((suffix == "も" || suffix == "でも") && before in "何誰") break
            // 「読んで」「泳いで」の「で」は活用（て形）で助詞ではない。
            if (suffix == "で" && before in "んい") break
            val nextS = s.dropLast(suffix.length)
            val nextR = r.dropLast(suffix.length)
            // 「行っても→行っ」「行ったら→行っ」のような活用の途中は作らない。
            if (nextS.endsWith('っ') || nextR.endsWith('っ')) break
            s = nextS
            r = nextR
            trimmed = true
        }
        if (!trimmed || r.length < 2 || s.isEmpty() || s.none { isContent(it) }) return null
        return r to s
    }

    /** 漢字・カタカナ・英数字（ひらがなと句読点以外で語の中身になる字）。 */
    internal fun isContent(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c == '々' ||
            c in '\u30A1'..'\u30FF' && c != '・' ||
            c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' ||
            c in '０'..'９' || c in 'ａ'..'ｚ' || c in 'Ａ'..'Ｚ'
}

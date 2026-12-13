package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

/**
 * 同音異義語はひらがな優先（2026-12-13、利用者案。既定オフ）。
 *
 * 並べ替えの最後に、1 位が漢字を含み、点差 [margin] 未満の下位に「1 位と漢字↔漢字の差し替えだけが違う候補」（同じ読みの別漢字）があれば、
 * 同音で迷っているとみて、1 位のその差の語を読み（ひらがな）に置き換えた文がプールにあるときだけ、それを 1 位に上げる。
 * プールに無い文は作らない。差の語の読みがひらがなでなければ（読みが取れない等）何もしない。
 *
 * 大検証 4,000 文（h57 表 s）での模擬（tools/eval_hark/hira_sim.py）: margin 0.25 で 誤漢字 594→525・exact 2355→2332（直し 3／壊し 26）・
 * かな化 591→693。数値は docs/HANDOFF-hark-1213.md。
 */
object HomophoneHiragana {
    /** 既定オフ。 */
    @Volatile
    @JvmStatic
    var enabled: Boolean = false

    /** 1 位と同音の別漢字候補の点差がこれ未満なら「迷っている」（リランカーの点の単位）。 */
    @Volatile
    @JvmStatic
    var margin: Double = 0.25

    private fun isKanji(c: Char) = c in '\u4E00'..'\u9FFF' || c == '々' || c == '〆' || c == 'ヶ'
    private fun hasKanji(s: CharSequence) = s.any { isKanji(it) }
    private fun isHiragana(s: String) = s.isNotEmpty() && s.all { it in '\u3041'..'\u3096' || it == 'ー' }

    /** a と b の LCS 差分の、一致しない連続区間 [i1, i2, j1, j2] の列。 */
    internal fun diffRegions(a: String, b: String): List<IntArray> {
        val n = a.length; val m = b.length
        val l = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            l[i][j] = if (a[i] == b[j]) l[i + 1][j + 1] + 1 else maxOf(l[i + 1][j], l[i][j + 1])
        val out = ArrayList<IntArray>()
        var i = 0; var j = 0; var si = -1; var sj = -1
        while (i < n || j < m) {
            if (i < n && j < m && a[i] == b[j]) {
                if (si >= 0) { out.add(intArrayOf(si, i, sj, j)); si = -1 }
                i++; j++
            } else {
                if (si < 0) { si = i; sj = j }
                if (j >= m || (i < n && l[i + 1][j] >= l[i][j + 1])) i++ else j++
            }
        }
        if (si >= 0) out.add(intArrayOf(si, i, sj, j))
        return out
    }

    /**
     * [strings]・[tokens]・[readings] はプールの候補ごと（[readings] は語ごとの読み）、[scores] は点、[order] は並べ替え後の順。
     * 1 位を替えるなら新しい順、替えないなら null。[isProtected] の候補（ユーザー辞書・学習）が 1 位なら何もしない。
     */
    fun apply(
        strings: List<String>,
        tokens: List<List<String>>,
        readings: List<List<String>>,
        scores: DoubleArray,
        order: List<Int>,
        isProtected: (Int) -> Boolean = { false },
    ): List<Int>? {
        if (!enabled || order.size < 2) return null
        val t = order[0]
        val top = strings[t]
        if (!hasKanji(top) || isProtected(t)) return null
        val toks = tokens[t]; val rds = readings[t]
        if (toks.size != rds.size || toks.joinToString("") != top) return null
        val ts = scores[t]
        for (k in 1 until order.size) {
            val c = order[k]
            if (ts - scores[c] >= margin) break
            val regs = diffRegions(top, strings[c])
            if (regs.isEmpty() || regs.any { r -> !hasKanji(top.subSequence(r[0], r[1])) || !hasKanji(strings[c].subSequence(r[2], r[3])) }) continue
            // 最初に見つかった同音の別漢字で決める: 差を覆う 1 位の語を読みに置き換えた文がプールにあれば上げる。
            val sb = StringBuilder()
            var p = 0
            for (w in toks.indices) {
                val a = p; val b = p + toks[w].length; p = b
                val covered = regs.any { r -> a < r[1] && r[0] < b }
                if (covered) {
                    if (!isHiragana(rds[w])) return null
                    sb.append(rds[w])
                } else sb.append(toks[w])
            }
            val target = sb.toString()
            val h = order.firstOrNull { strings[it] == target } ?: return null
            return listOf(h) + order.filter { it != h }
        }
        return null
    }
}

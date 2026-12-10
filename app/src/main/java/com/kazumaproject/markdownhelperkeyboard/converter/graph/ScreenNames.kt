package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment

/**
 * 画面に見えている人名・地名を、画面の表記のまま出す（2026-12-09、AI なし・決定的）。
 *
 * 1. 画面の文から名前らしい語を取る（[extract]）。漢字の並び全体（部分文字列は取らない）で、
 *    - 敬称・印（さん・くん・ちゃん・様・先生・氏・選手 …／市・町・村・区・県・駅 …）が続くもの（[Name.marked]）: 辞書に無い名前でもよい。
 *      1 字の名前は人の敬称つき（森さん）のときだけ。
 *    - 印の無い 2 字以上の並び: 打った読みで辞書がその並び全体を人名・地名（id.def 1921〜1928）として持つときだけ（ラティスで確かめる）。
 * 2. 読み: ラティス（GraphBuilder）の、その位置から始まるノードの表記で名前を前から食べていく（辞書の名前ならそのまま 1 ノード、
 *    辞書に無い名前は 1 字ずつの漢字の読みの組み合わせ）。2 字目以降は連濁（じま → しま）も引く。1 か所 [MAX_EXPANSIONS] 通りまで。
 *    辞書に無い組み合わせは、その表記のノードを足す（候補に出るように。コストは [NODE_COST]、選ばせるのは 3 の段）。
 * 3. 最終の 1 位（並べ替えの後）で、名前の読みの区間が **語の境目でちょうど** 区切られていて（部分一致はしない）、その区間の
 *    表記が画面の名前と違えば、画面の表記に替える（[select]）。替えないとき:
 *    - 区間の語に送り仮名など、ひらがなと漢字が混じる（大盛り・飽きた・上の）。
 *    - 区間がひらがなだけ・1 字の名前・区間の表記が辞書の普通の語（人名・地名でない、勇気 / 優希）のときは、手がかり（[cueAt]:
 *      打った読みで名前のすぐ後に敬称・印の読みが続く、または読み全体がその名前）が要る。
 *    - 区間の表記がすでに画面の語、または同じ区間に読める画面の名前が 2 つ以上。
 */
object ScreenNames {
    /** 設定のキー（画面の文脈の下）。 */
    const val PREF_KEY = "screen_names_exact_preference"
    const val DEFAULT_ON = true

    /** IMEService が設定から入れる（評価は環境変数）。オフならラティスも 1 位も何もしない。 */
    @Volatile
    @JvmStatic
    var enabled: Boolean = DEFAULT_ON

    const val NAME_MARK = '\uE001'
    const val KIND_PERSON = 'P'
    const val KIND_PLACE = 'L'
    const val KIND_PLAIN = 'N'

    const val NODE_COST = 6000
    const val PERSON_POS: Short = 1923
    const val PLACE_POS: Short = 1924
    const val MAX_EXPANSIONS = 64
    const val MAX_NAMES = 32
    const val MAX_NAME_LEN = 6

    /** 名前の印（漢字）。並びの末尾にあれば外して、残りを名前にする。長い順。 */
    private val PERSON_KANJI_SUFFIX = listOf(
        "選手", "先生", "社長", "部長", "課長", "係長", "先輩", "監督", "教授", "議員", "知事", "市長", "町長", "村長", "会長", "店長",
        "様", "氏", "君", "殿",
    )
    private val PLACE_KANJI_SUFFIX = listOf("市", "町", "村", "区", "県", "府", "郡", "駅")
    /** 敬称の読み → 1 語の候補の末尾にありうる表記（斉藤さん → 斉藤 + さん）。 */
    private val HONORIFIC_SURFACE = mapOf(
        "さん" to listOf("さん"), "くん" to listOf("くん", "君"), "ちゃん" to listOf("ちゃん"),
        "さま" to listOf("様", "さま"), "せんせい" to listOf("先生"), "し" to listOf("氏"),
    )
    // 「どの・はん」は普通の文に多い（方法どのくらい）ので印にしない
    private val PERSON_KANA_SUFFIX = listOf("さん", "くん", "ちゃん", "さま", "せんせい")

    /** 打った読みの手がかり（名前の直後）。 */
    private val PERSON_CUE = listOf(
        "さん", "くん", "ちゃん", "さま", "せんせい", "せんしゅ", "しゃちょう", "ぶちょう", "かちょう", "せんぱい", "かんとく", "きょうじゅ", "ぎいん",
    )
    private val PLACE_CUE = listOf("えき", "けん", "ちょう", "まち", "むら", "そん", "ぐん", "しない", "しやくしょ", "くやくしょ", "ふない")

    data class Name(val surface: String, val kind: Char) {
        val marked: Boolean get() = kind != KIND_PLAIN
    }

    data class Match(
        val start: Int,
        val end: Int,
        val surface: String,
        val kind: Char,
        /** 辞書に [surface] がこの読みで人名・地名としてある。 */
        val dictName: Boolean,
        /** 同じ区間の、人名・地名でない辞書の語の表記（漢字・カタカナを含むもの）。 */
        val common: Set<String>,
    )

    /** 直近のラティス（読みごと、最近の [RECENT] 件）で見つけた名前の区間（GraphBuilder が書き、IMEService・評価が [select] に渡す）。 */
    private const val RECENT = 16
    private val recent = object : LinkedHashMap<String, List<Match>>(RECENT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Match>>?): Boolean = size > RECENT
    }

    fun record(input: String, list: List<Match>) {
        synchronized(recent) { recent[input] = list }
    }

    fun forget(input: String) {
        synchronized(recent) { recent.remove(input) }
    }

    fun clearRecent() {
        synchronized(recent) { recent.clear() }
    }

    fun matchesFor(input: String): List<Match> = synchronized(recent) { recent[input] }.orEmpty()

    fun isKanji(c: Char): Boolean = c in '\u4E00'..'\u9FFF' || c == '々' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF'
    private fun isHiragana(c: Char): Boolean = c in 'ぁ'..'ゖ' || c == 'ー'
    private fun isNamePos(id: Short): Boolean = id in 1921..1928

    /**
     * 画面の文 [text] から名前（表記 + 種類）を取る。漢字の並び（ヶ・ノ を挟んでもよい）全体だけ。
     */
    fun extract(text: String): List<Name> {
        val out = LinkedHashMap<String, Char>()
        fun put(s: String, k: Char) {
            if (s.isEmpty() || s.length > MAX_NAME_LEN || !s.all { isKanji(it) || it == 'ヶ' }) return
            val prev = out[s]
            if (prev == null || prev == KIND_PLAIN) out[s] = k
        }
        var i = 0
        while (i < text.length) {
            if (!isKanji(text[i])) { i++; continue }
            var j = i + 1
            while (j < text.length && (isKanji(text[j]) || (text[j] == 'ヶ' && j + 1 < text.length && isKanji(text[j + 1])))) j++
            // 前がカタカナ・英数字に続く並び（データ・ベース名など）は名前として扱わない
            val before = if (i > 0) text[i - 1] else ' '
            val glued = before in 'ァ'..'ヺ' || before in 'A'..'Z' || before in 'a'..'z' || before in '0'..'9' ||
                before in 'Ａ'..'Ｚ' || before in 'ａ'..'ｚ' || before in '０'..'９'
            val run = text.substring(i, j)
            if (!glued) {
                val after = text.substring(j)
                var done = false
                for (suf in PERSON_KANJI_SUFFIX) {
                    if (run.length > suf.length && run.endsWith(suf)) {
                        // 1 字の敬称（様・氏・君・殿）の前が 1 字なら普通の語（仕様・同様・王様・暴君・彼氏・宮殿）。名前にしない
                        if (suf.length == 1 && run.length - 1 < 2) { done = true; break }
                        put(run.dropLast(suf.length), KIND_PERSON); done = true; break
                    }
                }
                if (!done) {
                    // 地名の並び（広島県尾道市御調町）は印ごとに切る。印の前が 2 字以上の塊だけを地名にする
                    var st = 0
                    for (k in run.indices) {
                        if (run[k].toString() !in PLACE_KANJI_SUFFIX || k - st < 2) continue
                        put(run.substring(st, k), KIND_PLACE)
                        done = true
                        st = k + 1
                    }
                }
                if (!done && PERSON_KANA_SUFFIX.any { after.startsWith(it) }) { put(run, KIND_PERSON); done = true }
                if (!done && run.length >= 2) put(run, KIND_PLAIN)
            }
            i = j
        }
        return out.entries.take(MAX_NAMES).map { Name(it.key, it.value) }
    }

    /** 画面の層に入れる行（表記 + 印 + 種類）。 */
    fun encode(n: Name): String = n.surface + NAME_MARK + n.kind

    fun decode(line: String): Name? {
        if (line.length < 3 || line[line.length - 2] != NAME_MARK) return null
        return Name(line.substring(0, line.length - 2), line.last())
    }

    fun isEncoded(line: String): Boolean = line.length >= 3 && line[line.length - 2] == NAME_MARK

    private val VOICED = mapOf(
        'が' to 'か', 'ぎ' to 'き', 'ぐ' to 'く', 'げ' to 'け', 'ご' to 'こ',
        'ざ' to 'さ', 'じ' to 'し', 'ず' to 'す', 'ぜ' to 'せ', 'ぞ' to 'そ',
        'だ' to 'た', 'ぢ' to 'ち', 'づ' to 'つ', 'で' to 'て', 'ど' to 'と',
        'ば' to 'は', 'び' to 'ひ', 'ぶ' to 'ふ', 'べ' to 'へ', 'ぼ' to 'ほ',
        'ぱ' to 'は', 'ぴ' to 'ひ', 'ぷ' to 'ふ', 'ぺ' to 'へ', 'ぽ' to 'ほ',
    )

    fun devoice(c: Char): Char? = VOICED[c]

    /** ラティスのノード 1 つ分（表記・読みの長さ・左 ID）。 */
    class Piece(val tango: String, val len: Int, val leftId: Short)

    /**
     * 読み [input] の中で、[names] の各名前が読める区間を探す。[nodesAt] = 位置から始まるノード、[rendakuAt] = 位置の 1 字を
     * 清音にして引いた辞書の語（連濁の 2 字目以降だけ使う）。
     */
    fun findMatches(
        input: String,
        names: List<Name>,
        nodesAt: (Int) -> List<Piece>,
        rendakuAt: (Int) -> List<Piece>,
    ): List<Match> {
        if (names.isEmpty() || input.isEmpty()) return emptyList()
        val out = ArrayList<Match>()
        val cacheNodes = HashMap<Int, List<Piece>>()
        val cacheRendaku = HashMap<Int, List<Piece>>()
        fun nodes(p: Int) = cacheNodes.getOrPut(p) { nodesAt(p) }
        fun rendaku(p: Int) = cacheRendaku.getOrPut(p) { if (p < input.length && devoice(input[p]) != null) rendakuAt(p) else emptyList() }
        for (name in names) {
            val s = name.surface
            if (name.kind != KIND_PERSON && s.length < 2) continue
            if (s.length == 1 && name.kind != KIND_PERSON) continue
            for (i in input.indices) {
                if (nodes(i).none { it.tango.isNotEmpty() && s.startsWith(it.tango) }) continue
                val ends = LinkedHashSet<Int>()
                var budget = MAX_EXPANSIONS
                fun dfs(p: Int, k: Int) {
                    if (budget <= 0) return
                    if (k == s.length) { ends.add(p); return }
                    if (p >= input.length) return
                    for (n in nodes(p)) {
                        if (n.tango.isEmpty() || !s.startsWith(n.tango, k)) continue
                        if (k > 0 && n.tango.length > 1 && !n.tango.all(::isKanji)) continue
                        budget--
                        dfs(p + n.len, k + n.tango.length)
                        if (budget <= 0) return
                    }
                    if (k > 0) for (n in rendaku(p)) {
                        if (n.tango.isEmpty() || !s.startsWith(n.tango, k)) continue
                        budget--
                        dfs(p + n.len, k + n.tango.length)
                        if (budget <= 0) return
                    }
                }
                dfs(i, 0)
                for (e in ends) {
                    val whole = nodes(i).filter { it.len == e - i }
                    val dictName = whole.any { it.tango == s && isNamePos(it.leftId) }
                    if (!name.marked && !dictName) continue
                    val common = whole.filter { it.leftId !in 1920..1929 && it.tango != s && it.tango.any { c -> !isHiragana(c) } }.map { it.tango }.toSet()
                    out += Match(i, e, s, name.kind, dictName, common)
                }
            }
        }
        return out
    }

    /** 読み [input] の位置 [end]（名前の直後）に、種類 [kind] の敬称・印の読みが続くか、名前が読み全体か。 */
    fun cueAt(input: String, start: Int, end: Int, kind: Char): Boolean {
        if (start == 0 && end == input.length) return true
        val list = when (kind) {
            KIND_PLACE -> PLACE_CUE
            KIND_PERSON -> PERSON_CUE
            else -> PERSON_CUE + PLACE_CUE
        }
        return list.any { input.startsWith(it, end) }
    }

    data class Replaced(val start: Int, val end: Int, val from: String, val to: String)

    data class Result(val string: String, val segments: List<CandidateConversionSegment>, val replaced: List<Replaced>)

    /**
     * 最終の 1 位の語分割 [segments]（読み [input] 全体を覆う）に、名前の区間 [matches] を当てる。[isScreenWord] = 表記が画面の語か
     * （ContextLexicon.wordBonus > 0）。替えるものが無ければ null。
     */
    fun select(
        input: String,
        segments: List<CandidateConversionSegment>,
        matches: List<Match>,
        isScreenWord: (String) -> Boolean,
        protect: ((start: Int, end: Int) -> Boolean)? = null,
    ): Result? {
        if (segments.isEmpty() || matches.isEmpty()) return null
        val names = matches.map { it.surface }.toSet()
        val bySpan = matches.groupBy { it.start to it.end }
        var segs = segments.toMutableList()
        val replaced = ArrayList<Replaced>()
        val used = BooleanArray(input.length + 1)
        for ((span, ms) in bySpan.entries.sortedByDescending { it.key.second - it.key.first }) {
            val (a, b) = span
            if ((a until b).any { used[it] }) continue
            if (protect != null && protect(a, b)) continue
            var i = segs.indexOfFirst { it.inputStart == a }
            if (i >= 0 && segs[i].inputEnd > b) {
                // 敬称まで 1 語の候補（斉藤さん）: 敬称の読み・表記で終わるときだけ、名前と敬称に分ける
                val sg = segs[i]
                val tail = input.substring(b, minOf(sg.inputEnd, input.length))
                val hs = HONORIFIC_SURFACE[tail]?.firstOrNull { sg.output.endsWith(it) && sg.output.length > it.length }
                if (hs == null) continue
                segs = (segs.subList(0, i) + CandidateConversionSegment(a, b, sg.output.dropLast(hs.length)) +
                    CandidateConversionSegment(b, sg.inputEnd, hs) + segs.subList(i + 1, segs.size)).toMutableList()
                i = segs.indexOfFirst { it.inputStart == a }
            }
            val j = segs.indexOfFirst { it.inputEnd == b }
            if (i < 0 || j < i) continue
            val covered = segs.subList(i, j + 1)
            val x = covered.joinToString("") { it.output }
            val surfaces = ms.map { it.surface }.toSet()
            if (x in surfaces) continue
            if (surfaces.size != 1) continue
            if (x in names || isScreenWord(x)) continue
            val m = ms.first()
            val hiraOnly = x.all(::isHiragana)
            val mixed = !hiraOnly && x.any(::isHiragana)
            if (mixed) continue
            val cue = cueAt(input, a, b, m.kind)
            // 辞書に無い読み（1 字ずつの組み合わせ）・ひらがなだけ・1 字の名前・普通の語とぶつかるときは手がかりが要る
            val needCue = hiraOnly || m.surface.length == 1 || !m.dictName || ms.any { x in it.common }
            if (needCue && !cue) continue
            if (m.surface.length == 1 && m.kind != KIND_PERSON) continue
            val newSeg = CandidateConversionSegment(a, b, m.surface)
            segs = (segs.subList(0, i) + newSeg + segs.subList(j + 1, segs.size)).toMutableList()
            for (p in a until b) used[p] = true
            replaced += Replaced(a, b, x, m.surface)
        }
        if (replaced.isEmpty()) return null
        return Result(segs.joinToString("") { it.output }, segs, replaced)
    }
}

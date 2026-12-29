package com.kazumaproject.graph

enum class MozcNodeType {
    NOR,
    BOS,
    EOS,
    CON,
    HIS,
}

enum class CandidateSource {
    SYSTEM,
    UNKNOWN,
    USER_DICTIONARY,
    LEARNED_DICTIONARY,
}

object MozcNodeAttributes {
    const val NONE = 0
    const val STARTS_WITH_PARTICLE = 1

    /** 方言の活用語尾を動詞語幹に付けた合成ノード（DialectInflectionNodes）。ラティス LM は語幹の表記で引く。 */
    const val DIALECT_INFLECTION = 1 shl 8

    /** 五段ワ行のウ音便過去の合成ノード（思うた・思た、UOnbinPastNodes）。ラティス LM は標準の連用タ接続（思っ）で引く。 */
    const val U_ONBIN_PAST = 1 shl 9

    /** ー を母音の伸ばしとして読んだひらがなの語（そー・よー、LongVowelNodes）。ラティス LM は置き換えた読み（そう）で引く。 */
    const val LONG_VOWEL = 1 shl 10

    /** 動詞の連用形＋行く/来る の合成ノード（買い行く・食べ来る、RenyouMotionNodes）。ラティス LM は前の動詞の表記で引く。 */
    const val RENYOU_MOTION = 1 shl 11

    /** 数＋助数詞を算用数字にしたノード（2代目・5日前、NumberCounterNodes）。ラティス LM は漢数字の表記で引く。 */
    const val ARABIC_NUMERAL = 1 shl 12
}

/**
 * ノードの出自（provenance）ビット。品詞・口語形校正の教師素性と、
 * 合成ノード群ごとの計測に使う。既定では記録だけで、コストには効かない
 * （FindPath.provenanceOffsets が空の間は挙動不変）。
 * 同じ表記・品詞で複数経路から来たノードはビットが合流する。
 */
object NodeProvenance {
    const val NONE = 0
    const val SYSTEM_DICT = 1 shl 0
    const val SYSTEM_USER_DICT = 1 shl 1
    const val USER_DICT = 1 shl 2
    const val LEARNED_DICT = 1 shl 3
    const val CONTEXT = 1 shl 4          // 文脈カタカナ語・画面の人名地名
    const val SUPPLEMENT = 1 shl 5       // SupplementLexicon
    const val NUMBER = 1 shl 6           // 複合数詞
    const val NUMBER_COUNTER = 1 shl 7   // 数＋助数詞
    const val RENYOU_MOTION = 1 shl 8
    const val DIALECT_INFLECTION = 1 shl 9
    const val U_ONBIN_PAST = 1 shl 10
    const val DROPPED_U_STEM = 1 shl 11
    const val ELONGATION = 1 shl 12
    const val LONG_VOWEL = 1 shl 13
    const val VOWEL_INTERJECTION = 1 shl 14
    const val KANA_DIALECT = 1 shl 15
    const val ENGLISH_READING = 1 shl 16
    const val WIKI = 1 shl 17
    const val WEB = 1 shl 18
    const val PERSON = 1 shl 19
    const val NEOLOGD = 1 shl 20
    const val KANA_SPAN = 1 shl 21      // 未知語・かな区間（既定オフ）
    const val UNKNOWN = 1 shl 22
    const val KATAKANA_STEM_ADJ = 1 shl 23
    const val S9_DIFF = 1 shl 24          // 読み込み済み S9 辞書の差分辺（既定オフ、S9DiffLexicon）

    /** 合成・補完系（辞書そのものではない）かどうか。校正の対象切り分け用。 */
    const val SYNTHETIC_MASK = SUPPLEMENT or NUMBER or NUMBER_COUNTER or RENYOU_MOTION or
        DIALECT_INFLECTION or U_ONBIN_PAST or DROPPED_U_STEM or ELONGATION or LONG_VOWEL or
        VOWEL_INTERJECTION or KANA_DIALECT or KANA_SPAN or KATAKANA_STEM_ADJ

    fun fromSource(source: String): Int = when (source) {
        "SYSTEM" -> SYSTEM_DICT
        "SYSTEM_USER" -> SYSTEM_USER_DICT
        "USER" -> USER_DICT
        "LEARN" -> LEARNED_DICT
        "CONTEXT" -> CONTEXT
        "SUPPLEMENT" -> SUPPLEMENT
        "NUMBER" -> NUMBER
        "NUMBER_COUNTER" -> NUMBER_COUNTER
        "RENYOU_MOTION" -> RENYOU_MOTION
        "DIALECT_INFLECTION" -> DIALECT_INFLECTION
        "U_ONBIN_PAST" -> U_ONBIN_PAST
        "DROPPED_U_STEM" -> DROPPED_U_STEM
        "ELONGATION" -> ELONGATION
        "LONG_VOWEL" -> LONG_VOWEL
        "VOWEL_INTERJECTION" -> VOWEL_INTERJECTION
        "DIALECT" -> KANA_DIALECT
        "ENGLISH_READING" -> ENGLISH_READING
        "WIKI" -> WIKI
        "WEB" -> WEB
        "PERSON" -> PERSON
        "NEOLOGD" -> NEOLOGD
        "KANA" -> KANA_SPAN
        "UNKNOWN" -> UNKNOWN
        "S9DIFF" -> S9_DIFF
        else -> NONE
    }

    fun names(mask: Int): List<String> = listOf(
        SYSTEM_DICT to "system", SYSTEM_USER_DICT to "system_user", USER_DICT to "user",
        LEARNED_DICT to "learned", CONTEXT to "context", SUPPLEMENT to "supplement",
        NUMBER to "number", NUMBER_COUNTER to "number_counter", RENYOU_MOTION to "renyou_motion",
        DIALECT_INFLECTION to "dialect_inflection", U_ONBIN_PAST to "u_onbin_past",
        DROPPED_U_STEM to "dropped_u_stem", ELONGATION to "elongation", LONG_VOWEL to "long_vowel",
        VOWEL_INTERJECTION to "vowel_interjection", KANA_DIALECT to "kana_dialect",
        ENGLISH_READING to "english", WIKI to "wiki", WEB to "web", PERSON to "person",
        NEOLOGD to "neologd", KANA_SPAN to "kana_span", UNKNOWN to "unknown",
        KATAKANA_STEM_ADJ to "katakana_stem_adj", S9_DIFF to "s9_diff",
    ).filter { mask and it.first != 0 }.map { it.second }
}

data class Node(
    val l: Short,
    val r: Short,
    var score: Int,
    var f: Int,
    var g: Int = 0,
    val tango: String,
    val len: Short,
    val yomiUsed: String,
    var sPos: Int,
    var prev: Node? = null,
    var next: Node? = null,
    var adjustedScore: Int = score,
    val mozcNodeType: MozcNodeType = MozcNodeType.NOR,
    val mozcAttributes: Int = MozcNodeAttributes.NONE,
    val candidateSource: CandidateSource = CandidateSource.SYSTEM,
    /** 出自ビット（NodeProvenance）。記録のみ、既定ではコストに効かない。 */
    var provenance: Int = NodeProvenance.NONE,
) {
    /** FindPath の後方探索が割り当てる一時 ID（探索のたびに上書き。equals/hashCode には含めない）。 */
    var searchId: Int = -1
    /** 文節区切り探索用の一時 ID（同上）。 */
    var searchSplitId: Int = -1

    /** LatticeLmCost 用キャッシュ（表記は不変なので語とハッシュは使い回せる）。 */
    var lmWordCache: String? = null
    var lmWordHash: Int = 0
    var lmWordHashValid: Boolean = false
    /** 文脈語キャッシュ（表と oovSplit が同じ間だけ有効）。 */
    var lmContextCache: String? = null
    var lmContextCacheTable: Any? = null
    var lmContextCacheOovSplit: Int = Int.MIN_VALUE
    var lmContextHash: Int = 0

    override fun toString(): String {
        return this.tango
    }
}

package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * S9検証・修正型の保護区間（2026-12-27、方向転換後の本線）。
 *
 * 学習・ユーザー辞書・確定履歴で決まった区間は、S9の検証・修正で
 * 自動採用の対象にしない。判別器が自動採用と言っても、ここで古典維持に倒す。
 * 印付け（人に選ばせる）は妨げない。
 *
 * 実データ接続:
 * - 学習・辞書: SegmentCandidateRecord.sources の
 *   "user_dictionary" / "learned_dictionary"（candidateType 2/3 由来）。
 * - 確定履歴: UserHistory の確定表記集合を呼び出し側が渡す
 *   （読み範囲×表記で照合。全文一致の無条件上書きとは別に、区間単位で守る）。
 * - 表記レイヤーで決まった表記は、意味が同じ差分として呼び出し側で除外する。
 */
object ProtectedSegments {
    private val PROTECTED_SOURCES = setOf("user_dictionary", "learned_dictionary")

    /** 古典側区間が保護対象か。確定表記は (読み, 表記) の集合で渡す。 */
    fun isProtected(
        classical: SegmentCandidateRecord?,
        confirmedSurfaces: Set<Pair<String, String>> = emptySet(),
    ): Boolean {
        if (classical == null) return false
        if (classical.sources.any { it in PROTECTED_SOURCES }) return true
        return (classical.reading to classical.surface) in confirmedSurfaces
    }

    enum class Decision { AUTO_ADOPT, MARK, KEEP_CLASSICAL }

    /**
     * 判別器の確率と保護から三択を決める。
     * 閾値はオフライン交差検証（s9_discriminator.py）で決める想定で、
     * 既定値は影評価の th=0.5 / 印帯 0.3 に対応する。
     */
    fun decide(
        discriminatorProb: Double,
        protected: Boolean,
        autoThreshold: Double = 0.5,
        markThreshold: Double = 0.3,
    ): Decision = when {
        protected -> Decision.KEEP_CLASSICAL
        discriminatorProb >= autoThreshold -> Decision.AUTO_ADOPT
        discriminatorProb >= markThreshold -> Decision.MARK
        else -> Decision.KEEP_CLASSICAL
    }
}

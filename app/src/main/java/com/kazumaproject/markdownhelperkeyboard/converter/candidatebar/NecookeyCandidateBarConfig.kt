package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/** Tunables for necookey's two-row candidate bar and the SUMIRE-LM reranker step. */
data class NecookeyCandidateBarConfig(
    /** Left context sent to the reranker is truncated to this many UTF-16 units (keeps the prompt short). */
    val maxLeftContextChars: Int = DEFAULT_MAX_LEFT_CONTEXT_CHARS,
    /** Right context sent to zenz is truncated to this many UTF-16 units. */
    val maxRightContextChars: Int = DEFAULT_MAX_RIGHT_CONTEXT_CHARS,
    /** N-best paths requested from Sumire for the conversion row (per-bunsetsu alternatives). */
    val conversionNBest: Int = DEFAULT_CONVERSION_N_BEST,
    /** Readings longer than this skip zenz (latency guard; Sumire's result stays). */
    val maxRerankInputLength: Int = DEFAULT_MAX_RERANK_INPUT_LENGTH,
    val maxTopRowCandidates: Int = DEFAULT_MAX_TOP_ROW_CANDIDATES,
    val maxBottomRowCandidates: Int = DEFAULT_MAX_BOTTOM_ROW_CANDIDATES,
) {
    /*
     * 長文高速化（2026-12-29）: 一気に入力して読みが長くなると、毎打鍵で
     * 予測（全文ラティス）・変換（全文ラティス）・hybrid pool（全文ラティス）を
     * 直列に回すためもたつく。エンジンは単一スレッド直列で、古い打鍵の計算も
     * キャンセルでは止まらないので、回す回数自体を読み長で減らす。
     *
     * 閾値の根拠: 20字超の読み全体への前方一致予測は当たる見込みが低い一方、
     * ラティスのコストは読み長とともに増える。32字は既存のリランカー上限
     * （[maxRerankInputLength]）で、それを超えると並べ替えも無いため変換
     * nBest はチップ代替用に4で足りる。hybrid（画面文脈同音対）は33〜48字では
     * リランカー無しで同音対だけが効く帯なので残し、48字超は3回目の全文
     * poolクエリを回さない。閾値以下（20字以下・hybrid 48字以下）は従来どおり。
     */

    /** 20字超の読みでは予測のエンジンクエリを省略する（安い予測は残す）。 */
    fun shouldSkipPredictionEngine(readingLength: Int): Boolean =
        readingLength > LONG_READING_LENGTH

    /**
     * 変換クエリの nBest。従来どおり設定値 [preferredNBest]（null は4）と
     * [conversionNBest] の大きい方を土台に、長い読みでは上限で絞る
     * （20字超で6、32字超で4）。上位経路の切り捨てなので1位は変わらない。
     */
    fun conversionNBestFor(readingLength: Int, preferredNBest: Int?): Int {
        val requested = maxOf(preferredNBest ?: 4, conversionNBest)
        return when {
            readingLength > VERY_LONG_READING_LENGTH ->
                minOf(requested, VERY_LONG_CONVERSION_N_BEST)
            readingLength > LONG_READING_LENGTH ->
                minOf(requested, LONG_CONVERSION_N_BEST)
            else -> requested
        }
    }

    /** hybrid（画面文脈同音対）の pool クエリを回してよい読み長か（48字まで）。 */
    fun isHybridReadingLength(readingLength: Int): Boolean =
        readingLength <= MAX_HYBRID_READING_LENGTH

    companion object {
        const val DEFAULT_MAX_LEFT_CONTEXT_CHARS = 40
        const val DEFAULT_MAX_RIGHT_CONTEXT_CHARS = 20
        const val DEFAULT_CONVERSION_N_BEST = 8
        const val DEFAULT_MAX_RERANK_INPUT_LENGTH = 32
        const val DEFAULT_MAX_TOP_ROW_CANDIDATES = 32
        const val DEFAULT_MAX_BOTTOM_ROW_CANDIDATES = 48

        /** これを超える読みは「長い読み」（予測エンジン省略・変換 nBest 絞り込み）。 */
        const val LONG_READING_LENGTH = 20
        const val LONG_CONVERSION_N_BEST = 6
        /** これを超える読みはリランカー上限（32字）も超える。 */
        const val VERY_LONG_READING_LENGTH = 32
        const val VERY_LONG_CONVERSION_N_BEST = 4
        /** hybrid（画面文脈同音対）の読み長上限。これを超えたら pool を回さない。 */
        const val MAX_HYBRID_READING_LENGTH = 48

        val DEFAULT = NecookeyCandidateBarConfig()
    }
}

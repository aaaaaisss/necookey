package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

import java.io.File

/**
 * 全読み候補の再採点器（リランカー）の差し替え口。実装は Android 非依存にして JVM テストで評価できるようにする。
 *
 * 入力: 左文脈 [context]（最大 NecookeyCandidateBarConfig.maxLeftContextChars 字）と、Sumire の全読み候補 pool
 *       （文節分離 N-best の上位 SumireLmGate.POOL_SIZE = 50、重複なし、Sumire の順）。各候補は [SumireLmReranker.Input]
 *       （表記・Sumire コスト・順位・文節数・候補種別・語分割の出力列）。
 * 出力: [cands] と同じ順・同じ長さのスコア（大きいほど良い）。並べ替え・同点処理・ユーザー辞書の保護は SumireLmGate が行う。
 * 手順は docs/RERANKER_HOOKUP.md。
 */
interface CandidateReranker {
    fun score(context: String, cands: List<SumireLmReranker.Input>): DoubleArray
    /** 口語成分（vlp/klp）の重み倍率。外部文脈が無いときだけ 1.25（2026-12-28 測定）。 */
    fun score(context: String, cands: List<SumireLmReranker.Input>, casualScale: Double): DoubleArray = score(context, cands)
}

/**
 * 表ディレクトリ（または [TableSource]）からリランカーを読む。端末（IMEService: 外部・内部 files/sumire_lm/、無ければアセット sumire_lm/ を直接）と
 * 評価（NK_RERANK_DIR）の両方がここを通る。
 * 新しい表形式は [formats] に 1 行足す（先に一致したものを使う）。どれにも当たらなければ null（リランカーなし）。
 */
object CandidateRerankers {
    class Format(
        val name: String,
        /** この形式の表に必須のファイル名（アセットからのコピー判定にも使う）。 */
        val requiredFiles: List<String>,
        val load: (TableSource) -> CandidateReranker?,
    )

    val formats: List<Format> = listOf(
        Format("sumire-lm-typed", SumireLmTyped.REQUIRED_FILES) { SumireLmTyped.load(it) },
        Format("sumire-lm-packed", SumireLmReranker.REQUIRED_FILES_PACKED) { SumireLmReranker.load(it) },
        Format("sumire-lm-od", SumireLmReranker.REQUIRED_FILES) { SumireLmReranker.load(it) },
    )

    fun load(dir: File): CandidateReranker? = if (!dir.isDirectory) null else load(FileTableSource(dir))

    /** [src]（ディレクトリ、または端末のアセット sumire_lm/ を直接 mmap する読み口）から読む。 */
    fun load(src: TableSource): CandidateReranker? =
        formats.firstNotNullOfOrNull { f -> if (f.requiredFiles.all { src.isFile(it) }) f.load(src) else null }
            .also { if (it != null) loadNkScore(src) else NkScoreStage.model = null }

    /** 点数表（表の下位 nks/、2026-12-17）を [NkScoreStage.model] に入れる。無い・壊れていれば null（従来どおり）。 */
    private fun loadNkScore(src: TableSource) {
        NkScoreStage.model = try {
            if (src.isFile(NkScore.DIR + "/meta.tsv")) NkScore.load(src.sub(NkScore.DIR)) else null
        } catch (e: Exception) { null }
    }

    /** アセット等のファイル名一覧が、いずれかの形式の表として揃っているか。 */
    fun isCompleteTable(names: Collection<String>): Boolean = formats.any { f -> f.requiredFiles.all { it in names } }
}

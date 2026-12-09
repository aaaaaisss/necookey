package com.kazumaproject.markdownhelperkeyboard.converter.graph

/**
 * 読み 1 字の学習語をラティスに入れる範囲（2026-12-09）。既定では入力全体が 1 字のときだけ（[GraphBuilder] の学習辞書の段）。
 * 評価で従来どおり（どの入力でも入れる）と比べるための切り替え。
 */
object LearnedSingleCharPolicy {
    @Volatile
    @JvmStatic
    var allowInLongerInput: Boolean = false
}

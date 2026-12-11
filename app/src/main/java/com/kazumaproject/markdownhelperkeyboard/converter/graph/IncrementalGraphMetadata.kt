package com.kazumaproject.markdownhelperkeyboard.converter.graph

/** Metadata carried only by graphs built from a one-character append. */
interface IncrementalGraphMetadata {
    val reusedThroughEndIndex: Int
    val forwardDpReusableThroughEndIndex: Int
        get() = reusedThroughEndIndex
    val conversionSignature: Int
    /** この写しの元になった構築（同じ構築の写しなら同じもの）。同じ長さの前向き DP の再利用（lean-1211）の照合用。 */
    val buildToken: Any?
        get() = null
}

package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * リランカー表のファイル群の読み口（2026-12-13）。ディレクトリ（[FileTableSource]: 外部ファイル領域・内部 files/・評価の NK_RERANK_DIR）と
 * APK のアセット（IMEService の AssetTableSource: 無圧縮のアセットを openFd の位置のまま mmap、コピーしない）を同じ読み込み手順で読む。
 * 名前は表の根からの相対パス（"v2/meta.tsv" も可）。
 */
interface TableSource {
    /** その名前のファイルがあるか。 */
    fun isFile(name: String): Boolean

    fun open(name: String): InputStream

    /** 読み取り専用で map（リトルエンディアン）。ヒープに載せない。 */
    fun map(name: String): ByteBuffer

    /** 下位ディレクトリ（feats.tsv の sub ブロック）。 */
    fun sub(name: String): TableSource

    fun readLines(name: String): List<String> = open(name).bufferedReader(Charsets.UTF_8).use { it.readLines() }

    fun forEachLine(name: String, action: (String) -> Unit) = open(name).bufferedReader(Charsets.UTF_8).use { r -> r.lineSequence().forEach(action) }
}

class FileTableSource(val dir: File) : TableSource {
    override fun isFile(name: String) = File(dir, name).isFile

    override fun open(name: String): InputStream = File(dir, name).inputStream()

    override fun map(name: String): ByteBuffer = RandomAccessFile(File(dir, name), "r").use { raf ->
        if (raf.length() == 0L) return ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)
        raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
    }

    override fun sub(name: String): TableSource = FileTableSource(File(dir, name))
}

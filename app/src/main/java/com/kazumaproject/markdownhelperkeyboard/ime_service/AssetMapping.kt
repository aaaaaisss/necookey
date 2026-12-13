package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.res.AssetManager
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.TableSource
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * アセットを mmap する（2026-12-13）。無圧縮で入っているアセット（build.gradle の noCompress）は APK の中の位置
 * （openFd の startOffset・length）をそのまま map するので、ヒープにもディスクにも写しを作らない。
 * 圧縮されていて openFd できないときだけ、読み切ってヒープの [ByteBuffer] にする（中身は同じ）。無ければ [FileNotFoundException]。
 */
internal fun AssetManager.mapAsset(path: String, heapFallback: Boolean = true): ByteBuffer {
    val fd = try {
        openFd(path)
    } catch (e: FileNotFoundException) {
        if (!heapFallback) throw e
        return open(path).use { ByteBuffer.wrap(it.readBytes()) }
    }
    return fd.use { afd ->
        if (afd.length == 0L) ByteBuffer.allocate(0)
        else afd.createInputStream().use { it.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.length) }
    }
}

/**
 * アセットの下のリランカー表（sumire_lm/）を、内部 files/ へコピーせずに読む口（2026-12-13）。大きいファイルは無圧縮のアセットを
 * そのまま mmap する（[mapAsset]、ヒープに読む代わりはしない: 圧縮されていれば失敗し、読み込みは null になる）。
 */
internal class AssetTableSource(
    private val am: AssetManager,
    private val root: String,
    private val listing: HashMap<String, Set<String>> = HashMap(),
) : TableSource {
    private fun list(path: String): Set<String> = synchronized(listing) {
        listing.getOrPut(path) { am.list(path)?.toSet().orEmpty() }
    }

    private fun path(name: String) = "$root/$name"

    override fun isFile(name: String): Boolean {
        val p = path(name)
        return p.substringAfterLast('/') in list(p.substringBeforeLast('/')) && list(p).isEmpty()
    }

    override fun open(name: String): InputStream = am.open(path(name))

    override fun map(name: String): ByteBuffer = am.mapAsset(path(name), heapFallback = false).order(ByteOrder.LITTLE_ENDIAN)

    override fun sub(name: String): TableSource = AssetTableSource(am, path(name), listing)
}

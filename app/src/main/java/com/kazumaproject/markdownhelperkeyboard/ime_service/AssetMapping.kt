package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.res.AssetManager
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * アセットを mmap する（2026-12-13）。無圧縮で入っているアセット（build.gradle の noCompress）は APK の中の位置
 * （openFd の startOffset・length）をそのまま map するので、ヒープにもディスクにも写しを作らない。
 * 圧縮されていて openFd できないときだけ、読み切ってヒープの [ByteBuffer] にする（中身は同じ）。無ければ [FileNotFoundException]。
 */
internal fun AssetManager.mapAsset(path: String): ByteBuffer {
    val fd = try {
        openFd(path)
    } catch (e: FileNotFoundException) {
        return open(path).use { ByteBuffer.wrap(it.readBytes()) }
    }
    return fd.use { afd ->
        if (afd.length == 0L) ByteBuffer.allocate(0)
        else afd.createInputStream().use { it.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.length) }
    }
}

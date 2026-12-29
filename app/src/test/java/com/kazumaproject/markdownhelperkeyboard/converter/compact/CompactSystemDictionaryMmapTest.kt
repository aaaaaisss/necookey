package com.kazumaproject.markdownhelperkeyboard.converter.compact

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.ObjectInputStream
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream

/** 圧縮辞書をメモリマップのまま読んだ値が、元のシリアライズ辞書と一致する。辞書共通化後は system 辞書を含まず、小さい辞書だけが入る。 */
class CompactSystemDictionaryMmapTest {
    private val appDir: File? = listOf(File("."), File("app")).firstOrNull {
        File(it, "src/main/assets/single_kanji/token_singleKanji.dat").isFile
    }

    @Test
    fun mappedSmallDictionaryMatchesSerializedSourceAndHasNoSystemDictionary() {
        val app = appDir
        assumeTrue(app != null)
        val kdict = File(app, "build/generated/compactSystemDictionary/assets/system/system.compact.kdict")
        assumeTrue(kdict.isFile)
        val dictionaries = FileInputStream(kdict).channel.use { channel ->
            CompactSystemDictionaryReader.read(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()))
        }
        // 主辞書は S9 辞書。compact 資産に system 辞書は入っていない。
        org.junit.Assert.assertFalse(CompactDictionaryKind.SYSTEM in dictionaries.dictionaries)
        val compact = dictionaries.get(CompactDictionaryKind.SINGLE_KANJI)

        val src = File(app!!, "src/main/assets/single_kanji")
        val tango = read(File(src, "tango_singleKanji.dat")) { LOUDS().readExternalNotCompress(it) }
        val yomi = read(File(src, "yomi_singleKanji.dat")) { LOUDSWithTermId().readExternalNotCompress(it) }
        val token = read(File(src, "token_singleKanji.dat")) { input -> TokenArray().also { it.readExternal(input) } }

        assertArrayEquals(tango.getAllLabels(), compact.tangoTrie.getAllLabels())
        assertArrayEquals(yomi.getAllLabels(), compact.yomiTrie.getAllLabels())
        assertArrayEquals(yomi.getAllTermIds(), compact.yomiTrie.getAllTermIds())
        assertArrayEquals(token.getPosTableIndices(), compact.tokenArray.getPosTableIndices())
        assertArrayEquals(token.getWordCosts(), compact.tokenArray.getWordCosts())
    }

    private fun <T> read(file: File, block: (ObjectInputStream) -> T): T {
        val raw = BufferedInputStream(FileInputStream(file))
        raw.mark(4)
        val head = ByteArray(4)
        val isZip = raw.read(head) == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
        raw.reset()
        val input = if (isZip) {
            ZipInputStream(raw).also { zip ->
                var entry = zip.nextEntry
                while (entry != null && entry.isDirectory) entry = zip.nextEntry
            }
        } else {
            raw
        }
        return input.use { ObjectInputStream(BufferedInputStream(it)).use(block) }
    }
}

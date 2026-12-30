package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 2026-12-30 実機「英字・数字を入れて数文字後に必ず固まる」の再現用。打鍵ごとの読みで変換し、時間を出す。 */
class MixedAsciiFreezeProbeTest {

    private fun request(input: String, mode: CandidateQueryMode, repo: UserDictionaryRepository) = KanaKanjiQueryRequest(
        input = input,
        mode = mode,
        bunsetsuSeparation = true,
        n = 30,
        mozcUtPersonName = true,
        mozcUtPlaces = true,
        mozcUtWiki = true,
        mozcUtNeologd = true,
        mozcUtWeb = true,
        userDictionaryRepository = repo,
        learnRepository = null,
        beamWidth = 20,
    )

    @Test
    fun probe() {
        val engine = TestEngineFactory.create()
        val repo: UserDictionaryRepository = mock()
        runBlocking {
            whenever(repo.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())
            whenever(repo.exactMatchesForConversion(any())).thenReturn(emptyList())
        }
        val session = KanaKanjiConversionSession(engine)
        val texts = listOf(
            "abcあいうえおかきくけこ",
            "aaaああああいいいい",
            "abcあいじょうりく",
            "abcdefあいじょうりくしたよ",
            "apkなんかいもやったけど",
            "pcもってきてね",
            "14けんのみせにいった",
            "AETHERのきどうがおそい",
            "aiのいんをだす",
            "2じかんごにいくね",
            "abc123あいうえおかきくけこ",
            "1d167dのばんごう",
        )
        val ex = Executors.newSingleThreadExecutor()
        for (t in texts) {
            for (len in 1..t.length) {
                val r = t.substring(0, len)
                for (mode in listOf(CandidateQueryMode.NO_TAB_DEFAULT, CandidateQueryMode.PREDICTION, CandidateQueryMode.CONVERSION)) {
                    val t0 = System.nanoTime()
                    val f = ex.submit<Int> { runBlocking { session.query(request(r, mode, repo)).candidates.size } }
                    val res = try { f.get(8, TimeUnit.SECONDS).toString() } catch (e: TimeoutException) { f.cancel(true); "TIMEOUT" } catch (e: Exception) { "ERR ${e.cause ?: e}" }
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    println("FREEZEPROBE\t$mode\t$r\t${ms}ms\t$res\tcap=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.backwardPopCapHits}")
                    if (res == "TIMEOUT") return
                }
                val t1 = System.nanoTime()
                val f = ex.submit<Int> { runBlocking { session.queryRerankPool(request(r, CandidateQueryMode.CONVERSION, repo), 30).candidates.size } }
                val res = try { f.get(8, TimeUnit.SECONDS).toString() } catch (e: TimeoutException) { f.cancel(true); "TIMEOUT" } catch (e: Exception) { "ERR ${e.cause ?: e}" }
                println("FREEZEPROBE\tPOOL\t$r\t${(System.nanoTime() - t1) / 1_000_000}ms\t$res\tcap=${com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath.backwardPopCapHits}")
                if (res == "TIMEOUT") return
            }
        }
    }
}

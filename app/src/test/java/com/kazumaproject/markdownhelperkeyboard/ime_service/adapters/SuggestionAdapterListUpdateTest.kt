package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.QuickActionsState
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuggestionAdapterListUpdateTest {

    /** 本家 #1656: 確定途中は表示中の行を残し、操作対象からは外す。次の結果で戻る。 */
    @Test
    fun retainedRowsStayVisibleButAreNotClickableUntilNextResult() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val candidates = listOf(
            Candidate(string = "今日", type = 1, length = 3u, score = 0),
            Candidate(string = "京", type = 1, length = 3u, score = 0),
        )
        adapter.submitContent(CandidateStripContent.Candidates(candidates = candidates))
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, adapter.itemCount)

        adapter.retainRowsUntilNextResult()
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, adapter.itemCount)
        assertTrue(adapter.suggestions.isEmpty())
        assertTrue(adapter.isRetainingRowsForNextResult)

        adapter.submitContent(CandidateStripContent.Candidates(candidates = candidates))
        assertEquals(candidates, adapter.suggestions)
        assertTrue(!adapter.isRetainingRowsForNextResult)

        adapter.retainRowsUntilNextResult()
        adapter.suggestions = emptyList()
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, adapter.itemCount)
        adapter.release()
    }

    @Test
    fun pendingEmptyDiffDoesNotReplaceResubmittedCustomLayoutPicker() {
        val executor = QueuedExecutor()
        val adapter = SuggestionAdapter(executor)
        val picker = CandidateStripContent.CustomLayoutPicker(
            layouts = listOf(
                CustomKeyboardLayout(name = "Custom", columnCount = 5, rowCount = 4)
            )
        )

        adapter.submitContent(picker)
        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, adapter.itemCount)

        adapter.submitContent(CandidateStripContent.Empty)
        adapter.submitContent(picker)

        assertEquals(
            "both sides of Picker -> Empty -> Picker must be submitted while Empty is pending",
            2,
            executor.pendingTaskCount
        )

        executor.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, adapter.itemCount)
        assertEquals(SuggestionAdapter.VIEW_TYPE_CUSTOM_LAYOUT_PICKER, adapter.getItemViewType(0))
        adapter.release()
    }

    @Test
    fun settingEqualSuggestionListDoesNotNotifyListUpdated() {
        val adapter = SuggestionAdapter()
        val candidates = listOf(candidate("今日"), candidate("京"))
        val firstUpdate = CountDownLatch(1)
        val updateCount = AtomicInteger(0)
        adapter.onListUpdated = {
            updateCount.incrementAndGet()
            firstUpdate.countDown()
        }

        adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = candidates
            )
        )
        drainMainUntil(firstUpdate)
        assertTrue("first candidate update should be committed", firstUpdate.await(0, TimeUnit.MILLISECONDS))
        updateCount.set(0)

        adapter.submitContent(
            CandidateStripContent.Candidates(
                candidates = candidates.toList()
            )
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, updateCount.get())
        adapter.release()
    }

    @Test
    fun incognitoQuickActionRequestsStartAnchorWithoutSuggestionListUpdate() {
        val adapter = SuggestionAdapter()
        val shortcuts = listOf(ShortcutType.SETTINGS, ShortcutType.EMOJI)
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = false,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = shortcuts,
                showIntegratedShortcuts = true
            )
        )
        drainMainUntil { adapter.itemCount == 2 }

        val startAnchorCount = AtomicInteger(0)
        val listUpdateCount = AtomicInteger(0)
        val firstAnchor = CountDownLatch(1)
        adapter.onStartAnchoredContentCommitted = {
            startAnchorCount.incrementAndGet()
            firstAnchor.countDown()
        }
        adapter.onListUpdated = {
            listUpdateCount.incrementAndGet()
        }

        adapter.setIncognitoIcon(ColorDrawable(Color.BLACK))
        adapter.submitContent(
            CandidateStripContent.EmptyState(
                showShortcutEntry = false,
                quickActions = QuickActionsState(
                    incognitoVisible = true,
                    undoEnabled = false,
                    redoEnabled = false,
                    reconvertEnabled = false,
                    undoText = "",
                    redoText = "",
                ),
                clipboardPreview = null,
                shortcutItems = shortcuts,
                showIntegratedShortcuts = true
            )
        )

        drainMainUntil(firstAnchor)
        assertTrue(
            "incognito leading action should request a start anchor",
            firstAnchor.await(0, TimeUnit.MILLISECONDS)
        )
        assertEquals(1, startAnchorCount.get())
        assertEquals(0, listUpdateCount.get())
        adapter.release()
    }

    private fun drainMainUntil(latch: CountDownLatch) {
        drainMainUntil { latch.count == 0L }
    }

    private fun drainMainUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun candidate(string: String): Candidate {
        return Candidate(
            string = string,
            type = 1.toByte(),
            length = string.length.toUByte(),
            score = 0,
            yomi = string
        )
    }

    private class QueuedExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()

        val pendingTaskCount: Int
            get() = tasks.size

        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeFirst().run()
            }
        }
    }
}

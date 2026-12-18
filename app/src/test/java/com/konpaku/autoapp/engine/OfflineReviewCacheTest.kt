package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingProposal
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineReviewCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { Store(temp.root) }
    private val cache = OfflineReview.Cache()
    private val source = Script(Game("demo.review", "Demo"), "原始", List(5) { Step("步骤 $it") })

    private suspend fun scan(script: Script, session: OfflineReview.Cache = cache): List<Int> {
        val pass = session.Pass(script, store)
        val visited = mutableListOf<Int>()
        for (i in script.steps.indices) {
            val row = pass.check(i, null, true) {
                visited += i
                ReviewItem(i, ReviewStatus.MATCHED, script.steps[i].name)
            }
            assertEquals(script.steps[i].name, row.detail)
        }
        return visited
    }

    @Test fun rechecksEditedStepAndBothNeighborsAndAllowsFullRefresh() = runBlocking {
        val all = source.steps.indices.toList()
        assertEquals(all, scan(source))
        val renamed = source.copy(name = "改名")
        assertTrue(scan(renamed).isEmpty())
        val edited = renamed.copy(steps = renamed.steps.mapIndexed { i, step ->
            if (i == 2) step.copy(reviewHint = ReviewHint("稍后处理")) else step
        })
        assertEquals(listOf(1, 2, 3), scan(edited))
        assertEquals(all, scan(edited, OfflineReview.Cache()))
        assertEquals(all, scan(edited.copy(game = edited.game.copy(width = 720))))
    }

    @Test fun detectsSameNameAndSizeReplacementInsideANestedOutcome() = runBlocking {
        val image = store.file(source, "variant.png")
        image.writeBytes(byteArrayOf(1, 2))
        val modified = image.lastModified()
        val outcome = Outcome(variants = listOf(ImageMarker(image.name, Region(1, 1, 20, 20))))
        val nested = Step("循环", Kind.LOOP, yes = listOf(Step("点击", outcome = outcome)))
        val script = source.copy(steps = source.steps.mapIndexed { i, step -> if (i == 2) nested else step })
        scan(script)
        assertTrue(scan(script).isEmpty())
        image.writeBytes(byteArrayOf(2, 1))
        image.setLastModified(modified)
        assertEquals(listOf(1, 2, 3), scan(script))
    }

    @Test fun revalidatesChangedSuggestionsAndRevokedPermission() = runBlocking {
        val suggestion = RecordingProposal(0, RecordingChange.FINISH, "建议", "", listOf(source.steps.first()))
        val row = ReviewItem(0, ReviewStatus.MATCHED, "检查", proposal = suggestion)
        cache.Pass(source, store).check(0, suggestion, true) { row }
        val revised = suggestion.copy(detail = "新建议")
        val checked = cache.Pass(source, store).check(0, revised, true) { row.copy(proposal = revised) }
        assertEquals(revised, checked.proposal)
        val blocked = cache.Pass(source, store).check(0, revised, false) { row.copy(proposal = null) }
        assertNull(blocked.proposal)
    }

    @Test fun unfinishedAndSupersededPassesCannotOverwriteCurrentRows() = runBlocking {
        val row = ReviewItem(0, ReviewStatus.MATCHED, "旧")
        val cancelled = launch {
            cache.Pass(source, store).check(0, null, true) {
                currentCoroutineContext().cancel()
                row
            }
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        val older = cache.Pass(source, store)
        val newer = cache.Pass(source, store)
        val current = row.copy(detail = "新")
        older.check(0, null, true) {
            newer.check(0, null, true) { current }
            row
        }
        assertSame(current, cache.Pass(source, store).check(0, null, true) { error("未复用新结果") })
    }
}

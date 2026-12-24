package com.konpaku.autoapp.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VersionReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val game = Game("example.version","Example")
    private val wait = Step("page",Kind.WAIT_TEXT,text="ready")
    private val script = Script(game,"one",listOf(wait))
    private val readable = { _: Script, _: String -> true }

    @Test fun firstObservationStoresVersionAndUnknownVersionDoesNotEraseIt() {
        val store = Store(folder.newFolder())
        val base = store.reviewUpdate(listOf(script),10,VersionMemory(),readable)
        assertEquals(10L,base.memory.current)
        assertTrue(base.scripts.isEmpty())
        val unknown = store.reviewUpdate(listOf(script),0,base.memory,readable)
        assertEquals(base.memory,unknown.memory)
        val next = store.reviewUpdate(listOf(script),11,unknown.memory,readable)
        assertEquals(10L,next.memory.previous)
        assertEquals("尚无当前版本实测",next.scripts.single().issues.single().message)
    }

    @Test fun detectsOldSamplesOnFirstScanAndNeverCreditsOfflinePicturesOrOptionalSkips() {
        val store = Store(folder.newFolder())
        val old = script.copy(steps=listOf(wait.copy(before="recorded.png")))
        val step = old.steps.single()
        Stability(store,old,3).record(step,AttemptResult.VERIFIED,100)
        val check = store.reviewUpdate(listOf(old),4,VersionMemory(),readable)
        assertEquals(3L,check.memory.previous)
        assertTrue(check.scripts.single().issues.single().message.contains("其他版本"))
        val live = Stability(store,old,4)
        live.record(step,AttemptResult.OPTIONAL,100)
        assertTrue(store.reviewUpdate(listOf(old),4,check.memory,readable).scripts.isNotEmpty())
        live.record(step,AttemptResult.VERIFIED,100)
        assertTrue(store.reviewUpdate(listOf(old),4,check.memory,readable).scripts.isEmpty())
        live.record(step,AttemptResult.RESULT_MISS,100)
        assertTrue(store.reviewUpdate(listOf(old),4,check.memory,readable).scripts.single()
            .issues.single().message.contains("未确认"))
    }

    @Test fun acknowledgementIsPerVersionAndPerRuleWithoutChangingLiveStatistics() {
        val store = Store(folder.newFolder())
        val update = store.reviewUpdate(listOf(script),9,VersionMemory(8),readable)
        val memory = Json.decodeFromString<VersionMemory>(Json.encodeToString(update.acknowledged()))
        assertTrue(store.reviewUpdate(listOf(script),9,memory,readable).scripts.isEmpty())
        assertTrue(Stability(store,script,9).track(wait).samples.isEmpty())
        assertEquals(1,store.reviewUpdate(listOf(script),10,memory,readable).scripts.size)
        val changed = script.copy(steps=listOf(wait.copy(text="new target")))
        assertEquals(1,store.reviewUpdate(listOf(changed),9,memory,readable).scripts.size)
        Stability(store,script,9).record(wait,AttemptResult.TARGET_MISS,20)
        assertTrue(store.reviewUpdate(listOf(script),9,memory,readable).scripts.single()
            .issues.single().message.contains("找不到"))
    }

    @Test fun nestedTargetsAreAddressableAndDisabledStepsDoNotTriggerUpdates() {
        val store = Store(folder.newFolder())
        val loop = Step("loop",Kind.LOOP,yes=listOf(wait,wait.copy(enabled=false)))
        val nested = script.copy(steps=listOf(loop))
        val other = script.copy(id="disabled",steps=listOf(wait.copy(enabled=false)))
        val review = store.reviewUpdate(listOf(nested,other),2,VersionMemory(1),readable)
        val row = review.scripts.single()
        assertEquals(nested,row.script)
        assertEquals(StepAddress(0,StepAddress(0)),row.issues.single().address)
    }

    @Test fun unreadablePicturesRemainActionableEvenAfterCurrentVersionPasses() {
        val store = Store(folder.newFolder())
        val target = Step("image",Kind.WAIT_IMAGE,image="target.png")
        val image = script.copy(steps=listOf(target))
        Stability(store,image,2).record(target,AttemptResult.VERIFIED,100)
        val broken = store.reviewUpdate(listOf(image),2,VersionMemory(1)) { _, file -> file != "target.png" }
        assertEquals(StepAddress(0),broken.scripts.single().issues.single().address)
        val restored = store.reviewUpdate(listOf(image),2,broken.acknowledged(),readable)
        assertTrue(restored.scripts.isEmpty())
        assertTrue(restored.memory.seen.isEmpty())
    }

    @Test fun rollbackAfterInterveningVersionObservationsDoesNotReuseHistoricalSuccess() {
        val store = Store(folder.newFolder())
        Stability(store,script,4).record(wait,AttemptResult.VERIFIED,100)
        Stability(store,script,5).record(wait,AttemptResult.VERIFIED,100)
        assertEquals(1,store.reviewUpdate(listOf(script),4,VersionMemory(5),readable).scripts.size)
    }

    @Test fun scriptsCreatedAfterTheUpdateAreNotMarkedAsOld() {
        val store = Store(folder.newFolder())
        val base = store.reviewUpdate(listOf(script),1,VersionMemory(),readable)
        val added = script.copy(id="added")
        val next = store.reviewUpdate(listOf(script,added),2,base.memory,readable)
        assertEquals(script,next.scripts.single().script)
        val latest = store.reviewUpdate(listOf(script,added),3,next.acknowledged(),readable)
        assertEquals(2,latest.scripts.size)
    }

    @Test fun brokenChildPictureLeadsToItsOwnStepInTheNegativeBranch() {
        val store = Store(folder.newFolder())
        val child = Step("check",Kind.WAIT_IMAGE,image="lost.png")
        val branch = Step("route",Kind.IF,text="A",otherwiseText="B",yes=listOf(wait),no=listOf(child))
        val conditional = script.copy(steps=listOf(branch))
        val review = store.reviewUpdate(listOf(conditional),2,VersionMemory(1)) { _,_ -> false }
        val issue = review.scripts.single().issues.single { it.message.contains("缺少画面") }
        assertEquals(StepAddress(0,StepAddress(0),false),issue.address)
    }
}

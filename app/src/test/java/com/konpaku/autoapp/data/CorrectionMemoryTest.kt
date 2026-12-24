package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CorrectionMemoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val step = Step("任务",Kind.TAP_TEXT,100,120,text="任务 40")
    private val game = Game("example.demo","Demo")
    private val script = Script(game,"A",listOf(step))
    private val revised = step.copy(text="任务",delayMs=700,timeoutMs=20_000,manual=true)

    @Test fun reopensAndAppliesOnlyOnRequestAcrossScripts() {
        val store = Store(temp.root)
        repeat(3) { store.learnEdit(script,step,revised) }
        val other = step.copy(text="任务 50",x=104)
        val second = Script(game,"B",listOf(other))
        val reopened = Store(temp.root)
        val hint = reopened.editsFor(second,other).single()
        assertEquals(other.copy(text="任务",delayMs=700,timeoutMs=20_000),hint.propose(other))
        assertEquals("任务 50",second.steps.single().text)
        reopened.forgetEdits()
        assertTrue(store.editsFor(script,step).isEmpty())
    }

    @Test fun requiresSameGameDisplayPositionAndKind() {
        val store = Store(temp.root)
        store.learnEdit(script,step,revised)
        for (wrong in listOf(game.copy(pkg="other.game"),game.copy(width=1120),game.copy(dpi=240)))
            assertTrue(store.editsFor(script.copy(game=wrong),step).isEmpty())
        for (other in listOf(step.copy(x=300),step.copy(kind=Kind.WAIT_TEXT),step.copy(text="邮件")))
            assertTrue(store.editsFor(script,other).isEmpty())
        assertTrue(store.editsFor(script.copy(shared=true),step).isEmpty())
    }

    @Test fun neverLearnSensitiveOrUnconfirmedChanges() {
        val store = Store(temp.root)
        store.learnEdit(script,step,revised.copy(manual=false))
        for (text in listOf("购买","確認","验证码","领取","password"))
            store.learnEdit(script,step,revised.copy(text=text))
        assertTrue(store.editsFor(script,step).isEmpty())
    }

    @Test fun skipsAreInformationalAndNeverChangeTimeoutBehavior() {
        val store = Store(temp.root)
        store.learnEdit(script,step,step.copy(manual=true,onTimeout=TimeoutAction.SKIP_STEP,timeoutMs=500))
        val note = store.editsFor(script,step).single()
        assertTrue(note.summary.contains("跳过"))
        assertEquals(step,note.propose(step))
        store.learnEdit(script,step,revised)
        val strict = step.copy(onTimeout=TimeoutAction.PAUSE)
        assertEquals(strict,store.editsFor(script,strict).first().propose(strict))
    }

    @Test fun masksRequireIdenticalTemplateContent() {
        val store = Store(temp.root)
        val target = Step("图标",Kind.TAP_IMAGE,100,120,image="icon.png")
        val mask = MaskGrid.excluding(BooleanArray(MaskGrid.WIDTH*MaskGrid.HEIGHT) { it<64 }).encode()
        val patched = target.copy(enhance=target.enhance.copy(mask=mask))
        store.file(script,target.image).writeBytes(byteArrayOf(1,2))
        store.learnEdit(script,target,patched.copy(manual=true))
        val other = Script(game,"B",listOf(target))
        val file = store.file(other,target.image)
        file.writeBytes(byteArrayOf(2,3))
        assertTrue(store.editsFor(other,target).isEmpty())
        file.writeBytes(byteArrayOf(1,2))
        assertEquals(patched,store.editsFor(other,target).single().propose(target))
    }

    @Test fun corruptedOrNewerHistoryCannotAffectTheEditor() {
        val store = Store(temp.root)
        store.learnEdit(script,step,revised)
        val file = temp.root.resolve("corrections-v1.json")
        file.writeText(file.readText().replace("\"version\":1","\"version\":2"))
        assertTrue(store.editsFor(script,step).isEmpty())
        file.writeText("{")
        assertTrue(store.editsFor(script,step).isEmpty())
        store.learnEdit(script,step,revised)
        assertEquals(1,store.editsFor(script,step).size)
    }

    @Test fun conditionsAndModeSwitchesAreForReferenceOnly() {
        val store = Store(temp.root)
        val condition = step.copy(kind=Kind.IF)
        store.learnEdit(script,condition,condition.copy(manual=true,text="活动"))
        val hint = store.editsFor(script,condition).single()
        assertTrue(hint.summary.contains("活动"))
        assertEquals(condition,hint.propose(condition))
        store.learnEdit(script,step,step.copy(manual=true,kind=Kind.TAP_IMAGE,image="icon.png"))
        assertEquals(step,store.editsFor(script,step).single().propose(step))
    }
}

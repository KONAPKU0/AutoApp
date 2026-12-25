package com.konpaku.autoapp.data

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FlowPlanTest {
    @get:Rule val temporary = TemporaryFolder()
    private val game = Game("sample.game", "游戏")
    private val monday = LocalDate.of(2026, 12, 7)
    private val login = Script(game, "进入主页", listOf(Step("进入"), Step("主页")))
    private val a = Script(game, "日常 A", listOf(Step("第一步"), Step("第二步")))
    private val b = Script(game, "日常 B", listOf(Step("第三步")))
    private val event = Script(game, "活动", listOf(Step("活动入口")))
    private val scripts = listOf(login, a, b, event)
    private val first = FlowPart(a.id, days = setOf(1), repeatCount = 2)
    private val second = FlowPart(b.id, days = setOf(2))
    private val activity = FlowPart(event.id)
    private val plan = FlowPlan(game, "每日", launchId = login.id, parts = listOf(first, activity, second))

    @Test fun wholeScriptsInOrderChangeWithDay() {
        val mon = plan.queue(scripts, monday)
        assertEquals(listOf(login to 1, a to 2, event to 1), mon)
        // Per-position evidence belongs to a runtime copy. The whole original
        // script, including step identities, must remain intact and reusable.
        assertNotSame(a, mon[1].first)
        assertSame(a.steps,mon[1].first.steps)
        assertEquals(first.id,mon[1].first.sampleSlot)
        assertEquals("",a.sampleSlot)
        assertEquals(listOf(login to 1, event to 1, b to 1), plan.queue(scripts, monday.plusDays(1)))
        assertEquals(listOf(login to 1, event to 1), plan.queue(scripts, monday.plusDays(6)))
        assertEquals(mon, plan.queue(scripts, monday.plusWeeks(1)))
    }

    @Test fun noEligibleScriptsAlsoSkipsLaunching() {
        val quiet = plan.copy(parts = listOf(first, activity.copy(enabled = false), second))
        assertTrue(quiet.queue(scripts, monday.plusDays(2)).isEmpty())
        assertEquals(listOf(login to 1, a to 2), quiet.queue(scripts, monday))
        assertTrue(plan.copy(parts = listOf(first.copy(enabled = false))).queue(scripts,monday).isEmpty())
    }

    @Test fun sameScriptCanOccupyDifferentPositionsOnDifferentDays() {
        val order = plan.copy(launchId = "", parts = listOf(
            FlowPart(event.id, days = setOf(1)), FlowPart(a.id), FlowPart(event.id, days = setOf(2))))
        assertEquals(listOf(event to 1, a to 1), order.queue(scripts, monday))
        assertEquals(listOf(a to 1, event to 1), order.queue(scripts, monday.plusDays(1)))
        assertEquals(listOf(a to 1), order.queue(scripts, monday.plusDays(2)))
    }

    @Test fun samePackageAndScreenRequiredNotDisplayName() {
        for (other in listOf(game.copy(pkg="other.game"), game.copy(width=720,height=1280), game.copy(dpi=180))) {
            assertNotNull(plan.problem(scripts.dropLast(1) + event.copy(game=other)))
        }
        assertNull(plan.problem(scripts.dropLast(1) + event.copy(game=game.copy(name="新名称"))))
        assertNotNull(plan.problem(scripts.dropLast(1)))
        assertNotNull(plan.problem(scripts.drop(1)))
    }

    @Test fun invalidPlanStopsBeforeFirstAction() {
        val bad = listOf(first.copy(repeatCount=0), first.copy(repeatCount=100), first.copy(days=emptySet()),
            first.copy(days=setOf(0)), first.copy(days=setOf(8)), first.copy(scriptId=login.id))
        for (part in bad) assertThrows(IllegalArgumentException::class.java) {
            plan.copy(parts=listOf(part)).queue(scripts,monday)
        }
        assertNotNull(plan.copy(parts=listOf(first,first)).problem(scripts))
        assertNotNull(plan.copy(parts=emptyList()).problem(scripts))
        assertNotNull(plan.copy(version=2).problem(scripts))
    }

    @Test fun savedFlowOnlyReferencesScriptsAndDeletionKeepsTheirMaterials() {
        val store = Store(temporary.root)
        scripts.forEach(store::save)
        store.snapshot(a,"target.png",byteArrayOf(1,2,3))
        store.saveFlow(plan)
        store.recordFlow(plan,"完成", listOf("开始","领取"))
        val restored = Store(temporary.root)
        assertEquals(plan,restored.flows().single())
        assertEquals("完成",restored.lastFlow(plan))
        assertThrows(IllegalArgumentException::class.java) { restored.delete(a) }
        restored.save(a.copy(name="周一新任务"))
        assertEquals("周一新任务",plan.queue(restored.scripts(),monday)[1].first.name)
        val reordered = plan.copy(parts=plan.parts.reversed())
        restored.saveFlow(reordered)
        assertEquals(reordered, restored.flows().single())
        restored.deleteFlow(plan)
        assertTrue(restored.flows().isEmpty())
        assertEquals(4, restored.scripts().size)
        assertArrayEquals(byteArrayOf(1,2,3), restored.file(a,"target.png").readBytes())
        assertThrows(IllegalArgumentException::class.java) { restored.deleteFlow(plan.copy(id="../scripts")) }
    }
}

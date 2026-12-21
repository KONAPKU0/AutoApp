package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageRoutesTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.pages","Demo")
    private val pages = listOf("Tasks", "Mailbox", "Home").map {
        SavedPage(it, "page-$it.png", it, Region(40,40,120,80), WordAnchor("Marker$it",180,60))
    }
    private val wait = Step("等待",Kind.WAIT_TEXT,text="Ready")
    private val action = Step("点击",Kind.TAP_TEXT,text="Tasks",outcome=Outcome("Home"))
    private val nested = Step("检查",Kind.LOOP,yes=listOf(wait),count=2)
    private val script = Script(game,"Demo",listOf(wait,action,nested,wait))
    private val rules = pages.zip(listOf<Int?>(2,1,null)) { page, i -> PageRule(page,i) }
    private fun Script.route(rows:List<PageRule> = rules) = withPageRoutes(rows,rows.map { it.page.image })

    @Test fun oneDestinationOnlyAndNoFallThrough() {
        val revised = script.route()
        assertEquals(3,revised.steps.size)
        val route = revised.steps[1]
        assertEquals(listOf(1,0,-1),route.pageRoutes)
        assertEquals(listOf(nested),route.actionsAtPage(0))
        assertEquals(listOf(action),route.actionsAtPage(1))
        assertTrue(route.actionsAtPage(2).isEmpty())
        assertNull(route.uniquePage { false })
        assertEquals(1,route.uniquePage { it.name == "Mailbox" })
        assertTrue(runCatching { route.uniquePage { true } }.isFailure)
        assertEquals(listOf(1),script.pageSuggestions(pages.first()))
    }

    @Test fun multiplePagesCanPointAtOneStepAndKeepInheritedCheck() {
        val original = script.copy(steps=listOf(action.copy(outcome=null),wait))
        val revised = original.route(rules.take(2).map { it.copy(index=0) })
        val route = revised.steps.first()
        assertEquals(2,revised.steps.size)
        assertEquals(listOf(0,0),route.pageRoutes)
        assertEquals(wait.text,route.no.single().outcome?.text)
    }

    @Test fun differentPagesOrUnknownFrameRestartConfirmation() {
        val frames = StableObservation()
        assertFalse(frames.observe(true,0))
        assertFalse(frames.observe(true,1))
        assertTrue(frames.observe(true,1))
        assertFalse(frames.observe(null))
        assertFalse(frames.observe(true,1))
    }

    @Test fun protectedJumpsAndRanges() {
        fun jump(distance:Int) = script.copy(steps=listOf(wait.copy(onTimeout=TimeoutAction.JUMP,jumpBy=distance))+
            script.steps.drop(1))
        assertEquals(2,jump(3).route().steps.first().jumpBy)
        assertTrue(runCatching { jump(2).route() }.isFailure)
        assertTrue(runCatching { script.route(listOf(rules[0],rules[1].copy(index=0))) }.isFailure)
        assertTrue(runCatching { script.route(rules.map { it.copy(index=null) }) }.isFailure)
    }

    @Test fun rejectCorruptMappingsAndUnsafeTimeout() {
        val route = script.route().steps[1]
        for (invalid in listOf(route.copy(stableObservation=false),route.copy(pageRoutes=listOf(-1,8,0)),
            route.copy(onTimeout=TimeoutAction.SKIP_STEP),route.copy(yes=route.yes.drop(1)),
            route.copy(yes=route.yes.map { it.copy(imageGroup=null) }))) {
            assertTrue(runCatching { checkScript(script.copy(steps=listOf(invalid)),1,null) }.isFailure)
        }
    }

    @Test fun copiesMarkersAndRejectsStaleEdits() {
        val store = Store(temp.newFolder())
        store.saveGames(listOf(game))
        store.save(script)
        pages.forEach { store.snapshot(profileAssets(game),it.image,byteArrayOf(1,2,3)) }
        store.saveAssist(game,GameAssist(pages=pages))
        val revised = store.applyPageRoutes(script,rules)
        assertEquals(revised,store.scripts().single())
        assertTrue(runCatching { store.applyPageRoutes(script,rules) }.isFailure)
        pages.forEach { store.removePage(game,it) }
        revised.steps[1].yes.forEach { assertTrue(store.file(script,it.image).isFile) }
    }
}

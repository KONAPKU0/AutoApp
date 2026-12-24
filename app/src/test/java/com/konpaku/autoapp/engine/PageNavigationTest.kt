package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class PageNavigationTest {
    private val game=Game("example.routes","Demo")
    private val nav=Step("打开任务",Kind.TAP_TEXT,x=200,y=160,text="Tasks",before="before.jpg",after="after.jpg")
    private fun edge(a:String,b:String,n:Int=0)=NavEdge("demo",n,a,b,"hash")

    @Test fun shortestPathIsBoundedAndNeverRevisitsAPage() {
        val ab=edge("A","B")
        val bc=edge("B","C")
        val cd=edge("C","D")
        val graph=listOf(ab,bc,cd,edge("D","E"),edge("B","A"),edge("A","A"))
        assertEquals(listOf(ab,bc,cd),graph.uniqueRoute("A","D"))
        assertNull(graph.uniqueRoute("A","E"))
        assertNull(graph.uniqueRoute("A","A"))
        assertNull(graph.uniqueRoute("E","A"))
        val direct=edge("A","D")
        assertEquals(listOf(direct),(graph+direct).uniqueRoute("A","D"))
    }

    @Test fun equallyShortRoutesOrConflictingButtonsRequireManualSelection() {
        val options=listOf(edge("A","B"),edge("A","C"),edge("B","D"),edge("C","D"))
        assertNull(options.uniqueRoute("A","D"))
        assertNull((options+edge("A","B",1)).uniqueRoute("A","B"))
        assertNull(List(13) { edge("A",it.toString()) }.uniqueRoute("A","1"))
    }

    @Test fun approvalExcludesUnrecordedOrRiskyNavigationAndIndependentTimeoutPolicies() {
        assertTrue(nav.permitsNavigation())
        for (step in listOf(nav.copy(kind=Kind.TAP_IMAGE),nav.copy(kind=Kind.TAP),
                nav.copy(text="领取"),nav.copy(text="Home|Buy"),nav.copy(text="Close"),
                nav.copy(name="确认购买"),nav.copy(enabled=false),nav.copy(allowRetry=false),
                nav.copy(verifyResult=false),nav.copy(before=""),nav.copy(after="before.jpg"),
                nav.copy(otherwiseText="Home"),nav.copy(onTimeout=TimeoutAction.SKIP_STEP)))
            assertFalse(step.permitsNavigation())
        assertTrue(Step("目标",Kind.WAIT_TEXT,text="Menu",before="sample.png").navigationGoal())
        assertFalse(nav.copy(onTimeout=TimeoutAction.PAUSE).navigationGoal())
        assertFalse(nav.copy(text="Loading",kind=Kind.WAIT_TEXT).navigationGoal())
    }

    @Test fun permitIsBoundToApprovedScriptsDisplayPagesAndRecordings() {
        val dir=Files.createTempDirectory("routes").toFile()
        val store=Store(dir)
        val goal=Script(game,"目标",listOf(Step("检查",Kind.WAIT_TEXT,text="Done",before="target.png")))
        val demo=Script(game,"演示",listOf(nav))
        val pages=listOf("Home","Tasks").map { name ->
            SavedPage(name,"page-$name.png",name,Region(12,12,120,60),WordAnchor("Menu",100,40))
        }
        try {
            store.save(goal)
            store.save(demo)
            store.saveAssist(game,GameAssist(pages=pages))
            pages.forEach { store.file(profileAssets(game),it.image).writeBytes(byteArrayOf(5,6)) }
            store.file(demo,nav.before).writeBytes(byteArrayOf(1,2))
            store.file(demo,nav.after).writeBytes(byteArrayOf(2,3))
            val link=NavEdge(demo.id,0,"Home","Tasks",store.navProof(demo,0))
            val permit=NavigationPermit(store.navRevision(goal,pages),listOf(link))
            assertNull(store.navigationPermit(goal))
            store.approveNavigation(goal,permit)
            assertEquals(permit,store.navigationPermit(goal))
            assertEquals(demo,store.boundNavigation(goal,permit)[link])
            fun fails()=assertTrue(runCatching { store.boundNavigation(goal,permit) }.isFailure)
            store.save(demo.copy(game=game.copy(pkg="another.package")))
            fails()
            store.save(demo.copy(game=game.copy(dpi=240)))
            fails()
            store.save(demo)
            store.file(demo,nav.before).writeBytes(byteArrayOf(7,8))
            fails()
            store.file(demo,nav.before).writeBytes(byteArrayOf(1,2))
            store.file(profileAssets(game),pages.first().image).writeBytes(byteArrayOf(9))
            fails()
            store.approveNavigation(goal,null)
            assertNull(store.navigationPermit(goal))
        } finally { dir.deleteRecursively() }
    }
}

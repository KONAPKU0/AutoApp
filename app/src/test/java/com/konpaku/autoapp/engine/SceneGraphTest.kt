package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.StepAddress
import org.junit.Assert.*
import org.junit.Test

class SceneGraphTest {
    @Test fun multilingualTitlesTolerateOcrSpacingButNotChangingCounters() {
        val words=listOf(Landmark("Daily Tasks",110,90),Landmark("任務一覧",600,440),
            Landmark("每日任務 ４０",110,600),Landmark("剩餘 3",600,500))
        val page=landmarks(words)!!
        assertEquals(2,page.anchors.size)
        assertTrue(page.agrees(landmarks(words.drop(1)+Landmark("DAILYTASKS",120,95))!!))
        assertNull(landmarks(words+Landmark("daily tasks",115,530)))
    }

    @Test fun longSimulationKeepsEveryEdgeAndGroupsRepeatedPages() {
        val pages=List(16) { i ->
            landmarks(listOf(Landmark("Header"+('A'+i),100,80),Landmark("Inventory",600,620)))!!
        }
        val rows=List(1000) { n ->
            SimulationRow(StepAddress(n),SimulationProbe(SimulationStatus.MATCH,""),
                origin=pages[n%16],destination=pages[(n+1)%16])
        }
        val graph=SimulationReport(rows,emptyList()).graph
        assertEquals(16,graph.pages.size)
        assertEquals(1000,graph.edges.size)
        assertTrue(graph.edges.zipWithNext().all { it.first.to==it.second.from })
    }

    private fun home(shift:Int=0) = listOf(Landmark("Home",100+shift,120),Landmark("Daily",800,750+shift),
        Landmark("Shop",100,900),Landmark("40",100,200),Landmark("Claim",200,500),Landmark("Claim",300,500))
    @Test fun countersAndRepeatedActionsCannotIdentifyAnotherPage() {
        val first=landmarks(home())!!
        assertEquals(3,first.anchors.size)
        assertTrue(first.agrees(landmarks(home(22))!!))
        assertFalse(first.agrees(landmarks(home().drop(1)+Landmark("Inbox",120,130))!!))
        assertNull(landmarks(home().takeLast(3)))
        assertNull(landmarks(listOf(Landmark("Health",100,100),Landmark("Mana",120,125))))
    }
    @Test fun graphTracksActualPairsAndAbstainsBetweenTwoSimilarPages() {
        fun row(i:Int,a:Scene?,b:Scene?) = SimulationRow(StepAddress(i),SimulationProbe(SimulationStatus.MATCH,""),
            origin=a,destination=b)
        val a = landmarks(home())
        val b = landmarks(home(90))
        val graph = SceneGraph(listOf(row(0,a,b),row(1,b,a),row(2,landmarks(home(45)),null)))
        assertEquals(2,graph.pages.size)
        assertEquals(listOf(0,1,null),graph.edges.map { it.from })
        assertEquals(listOf(1,0,null),graph.edges.map { it.to })
        assertTrue(a!!.neighbours(740,750).contains("右侧「Daily」"))
    }
}

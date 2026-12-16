package com.konpaku.autoapp.engine
import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ButtonMatchTest {
    @Test fun fullWidthAndSpaces() {
        listOf("代行40","代 行３９","代行（剩余38次）","代行").forEach { assertTrue(matchesButton(it,"代行",true)) }
        assertFalse(matchesButton("代行39","代行",false))
        assertTrue(matchesButton("代 行 ４０","代行40",false))
    }
    @Test fun stateAndDialogGuardsStayExact() {
        assertFalse(matchesButton("已領取","領取",true))
        assertFalse(matchesButton("未领取","领取",true))
        assertFalse(matchesButton("accept purchase","accept",true))
        assertFalse(matchesButton("OK","O",true))
        assertFalse(matchesText("代行40","代行"))
        assertFalse(matchesButton("其他","|",true))
    }
    @Test fun emptyOptionsAndOutsideAnchorsAreRejected() {
        val s=Script(Game("example.app","Demo"),"A",listOf(Step("A",Kind.TAP_TEXT,text="A|")))
        assertThrows(IllegalArgumentException::class.java){ checkScript(s,1,null) }
        assertThrows(IllegalArgumentException::class.java){
            checkScript(s.copy(steps=listOf(Step("B",Kind.TAP_IMAGE,image="x.png",templateBox=Region(-1,0,12,24)))),1,null)
        }
    }
}

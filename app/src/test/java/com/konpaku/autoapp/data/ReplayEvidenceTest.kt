package com.konpaku.autoapp.data

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayEvidenceTest {
    @get:Rule val folder=TemporaryFolder()
    private val marker=Outcome(text="Next")
    private val action=Step("打开",Kind.TAP_TEXT,text="Open",outcome=marker)
    private val script=Script(Game("example.demo","示例"),"脚本",listOf(action))
    private val point=StepAddress(0)
    private val before=byteArrayOf(1,2,3)
    private val after=byteArrayOf(4,5,6)

    @Test fun optInCompletePairsOnlyAndPrivateCleanup() {
        val root=folder.root
        val unrelated=File(root,"scripts").apply { mkdir() }
        val cache=ReplayEvidence(root)
        cache.save(script,point,marker,before,after)
        assertEquals(0L,cache.used())
        cache.enabled=true
        cache.save(script,point,null,before,null)
        cache.save(script,point,marker,before,null)
        cache.save(script,point,marker,null,after)
        assertEquals(0L,cache.used())
        cache.save(script,point,marker,before,after)
        val reopened=ReplayEvidence(root)
        assertNull(reopened.read(script,point,marker))
        reopened.enabled=true
        val pair=requireNotNull(reopened.read(script,point,marker))
        assertArrayEquals(before,pair.target)
        assertArrayEquals(after,pair.result)
        assertTrue(reopened.clear())
        assertEquals(0L,cache.used())
        assertTrue(unrelated.isDirectory)
    }

    @Test fun stepEditsParentConditionsAndImplicitCompletionInvalidateFrames() {
        val cache=ReplayEvidence(folder.root).apply { enabled=true }
        val parent=Step("选择",Kind.IF,text="A",yes=listOf(action.copy(outcome=null)))
        val chain=script.copy(steps=listOf(parent))
        val child=StepAddress(0,point)
        cache.save(chain,child,marker,before,after)
        assertNotNull(cache.read(chain,child,marker))
        assertNull(cache.read(chain.copy(id="other"),child,marker))
        assertNull(cache.read(chain.copy(game=chain.game.copy(width=640)),child,marker))
        assertNull(cache.read(chain.copy(steps=listOf(parent.copy(text="B"))),child,marker))
        assertNull(cache.read(chain.copy(steps=listOf(parent.copy(yes=listOf(action)))),child,marker))
        assertNull(cache.read(chain,child,marker.copy(text="Other")))
        assertNull(cache.read(chain,child.copy(positive=false),marker))
    }

    @Test fun capEvictsOlderEntriesAndBrokenFramesAreIgnored() {
        val cache=ReplayEvidence(folder.root,budget=100L).apply { enabled=true }
        cache.save(script,point,marker,before,after)
        assertNotNull(cache.read(script,point,marker))
        val wait=script.copy(id="wait",steps=listOf(Step("等待",Kind.WAIT_TEXT,text="Open")))
        cache.save(wait,point,null,before,null)
        assertNull(cache.read(script,point,marker))
        val single=requireNotNull(cache.read(wait,point,null))
        assertArrayEquals(before,single.target)
        assertNull(single.result)
        assertTrue(cache.used() in 1L..100L)
        folder.root.walkTopDown().single { it.isFile }.writeBytes(byteArrayOf(9))
        assertNull(cache.read(wait,point,null))
    }
}

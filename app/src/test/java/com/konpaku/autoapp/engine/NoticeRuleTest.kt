package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class NoticeRuleTest {
    private val game = Game("example.notices","Demo")
    private val box = Region(560,60,606,98)
    private val close = Step("关闭公告",Kind.TAP_IMAGE,x=583,y=79,before="before-2.jpg",
        templateBox=box,image="close.png",region=Region(550,50,616,108),threshold=.94f,
        imageGroup=ImageGroup(box,anchor=WordAnchor("公告",-175,10)),allowRetry=false,
        outcome=Outcome(text="Home"))
    private val helper = Script(game,"Test",listOf(close))
    private val rule = PopupRule("公告",helper.id,stepsDigest=helper.popupDigest(),learnedFrom="recorded")
    private val profile = GameAssist(popups=listOf(rule))

    @Test fun registerOnlyForOtherScriptsAndRejectAmbiguousOrSensitivePrompts() {
        profile.validate()
        rule.requireHelper(helper)
        assertTrue(profile.forRoute("recorded").popups.isEmpty())
        assertTrue(profile.forRoute(helper.id).popups.isEmpty())
        val rules = profile.forRoute("other").popups
        val heading = "公告" to .98f
        assertEquals(rule,selectPopup(rules,listOf(heading)))
        assertNull(selectPopup(rules,listOf("关闭" to .99f)))
        for (extra in listOf("领取","公告","Claim","受取"))
            assertTrue(runCatching { selectPopup(rules,listOf(heading,extra to .98f)) }.isFailure)
    }

    @Test fun evenRecomputedDigestCannotBypassRequiredEvidence() {
        for (tap in listOf(close.copy(imageGroup=null),close.copy(allowRetry=true),
            close.copy(outcome=null),close.copy(verifyResult=false),close.copy(threshold=.80f))) {
            val changed = helper.copy(steps=listOf(tap))
            val revised = rule.copy(stepsDigest=changed.popupDigest())
            assertTrue(runCatching { revised.requireHelper(changed) }.isFailure)
        }
    }
}

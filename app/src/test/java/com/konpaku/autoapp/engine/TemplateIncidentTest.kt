package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class TemplateIncidentTest {
    private val step = Step("菜单", Kind.TAP_IMAGE, x = 45, y = 52, image = "menu.png",
        before = "home.jpg", templateBox = Region(26,34,62,69), region = Region(18,14,84,88),
        outcome = Outcome(text = "选项"))
    private val script = Script(Game("sample.app","Demo"), "Menu", listOf(step))
    private fun incident(source: Script = script, target: Step = step, sent: Boolean = false,
                         image: String = "failure-101.jpg", reason: String = "菜单 · 等待目标超时") =
        TemplateIncident.at(source, 0, target, sent, image, reason)

    @Test fun boundToOneLivePositionAndOneUnsentLookup() {
        val ticket = requireNotNull(incident())
        val record = TaskRecord("run","2026-01-01","sample.app","Demo","","","",script.id,"Menu",1,
            TaskState.FAILED,101,101,1,"菜单 · 等待目标超时","failure-101.jpg")
        assertTrue(ticket.matches(script, record))
        assertFalse(ticket.matches(script.copy(), record))
        assertFalse(ticket.matches(script, record.copy(step = 2)))
        assertFalse(ticket.matches(script, record.copy(state = TaskState.REVIEW)))
        assertFalse(ticket.matches(script, record.copy(failureImage = "failure-100.jpg")))
        assertNull(incident(sent = true))
        assertNull(incident(image = "failure.jpg"))
        assertNull(incident(target = step.copy()))
        assertNull(incident(reason = "菜单 · 等待点击结果超时"))
    }

    @Test fun neverReplacesManualOrConsequentialRules() {
        for (unsafe in listOf(step.copy(name = "领取奖励"), step.copy(name = "购买道具"),
            step.copy(name = "兌 換"), step.copy(verifyResult = false), step.copy(outcome = null),
            step.copy(enabled = false), step.copy(kind = Kind.WAIT_IMAGE),
            step.copy(enhance = Enhancement(autoMaskDisabled = true)),
            step.copy(enhance = Enhancement(mask = MaskGrid.empty.rectangle(.02f,.03f,.25f,.3f).encode())))) {
            assertNull(incident(script.copy(steps = listOf(unsafe)), unsafe, reason = unsafe.name + " · 等待目标超时"))
        }
    }
}

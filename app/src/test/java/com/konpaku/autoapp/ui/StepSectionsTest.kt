package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.RepairReason
import org.junit.Assert.*
import org.junit.Test

class StepSectionsTest {
    @Test fun summaryShowsActiveImageOptionsWithoutShowingInactiveImageInTextMode() {
        val area = Region(20,30,120,80)
        val rule = RecognitionRule(MatchMode.IMAGE,"标题","button.png",area,.91f,
            enhance=Enhancement(gray=true,method=PictureMethod.SCALE),
            group=ImageGroup(area,extra=listOf("extra.png"),anchor=WordAnchor("标签",0,10),negative=listOf("other.png")))
        val summary = rule.recognitionSummary()
        for (item in listOf("图片","91%","局部","图像增强",PictureMethod.SCALE.title,"文字锚点","多模板","反例"))
            assertTrue(item,summary.contains(item))
        val text = rule.copy(mode=MatchMode.TEXT).recognitionSummary()
        assertTrue(text.contains("标题"))
        assertFalse(text.contains("多模板"))
        assertFalse(text.contains("91%"))
        assertEquals("", rule.copy(mode=MatchMode.ORIGINAL).advancedSummary())
    }

    @Test fun guidanceGivesAnActionForEachKindOfIssue() {
        assertTrue(RepairReason.entries.all { it.nextAction().isNotBlank() && it.nextAction()!=it.title })
        assertTrue(RepairReason.RESULT.nextAction().contains("操作后"))
        assertTrue(RepairReason.UNSTABLE.nextAction().contains("蒙版"))
    }
}

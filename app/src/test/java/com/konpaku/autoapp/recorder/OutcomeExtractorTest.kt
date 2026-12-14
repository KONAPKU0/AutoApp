package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Step
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeExtractorTest {
    @Test fun newPageLabelsAreRecognizableAcrossLanguages() {
        for (word in listOf("每日任务", "每日任務", "ミッション", "Daily Missions")) {
            assertTrue(word, OutcomeExtractor.usefulLabel(word))
        }
    }

    @Test fun transientOrAmbiguousLabelsAreNeverDestinations() {
        for (word in listOf("通信中", "Loading", "Connecting...", "確認", "返回", "充值", "购买",
            "ログイン", "UID12345", "123", "18:03", "1/7", "A|B", "一键领取", "Cancel", "X")) {
            assertFalse(word, OutcomeExtractor.usefulLabel(word))
        }
    }

    @Test fun noJoiningAcrossPausesOrDeletedSteps() {
        val first = Step("点击", before = "before-2.jpg")
        val following = Step("点击", before = "before-3.jpg", delayMs = 700)
        assertTrue(OutcomeExtractor.follows(first, following))
        assertFalse(OutcomeExtractor.follows(first.copy(breakAfter = true), following))
        assertFalse(OutcomeExtractor.follows(first, following.copy(delayMs = 0)))
        assertFalse(OutcomeExtractor.follows(first, following.copy(before = "before-4.jpg")))
        assertFalse(OutcomeExtractor.follows(first, following.copy(before = "unrelated.jpg")))
    }
}

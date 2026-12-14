package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class DialogReviewTest {
    private val report=Diagnosis(Step("私人自定义",Kind.WAIT_TEXT,text="领取"),true,false,
        popup=true,observed=listOf("确定","邮件","昵称123"),hasFrame=true,dialog=DialogReview.NETWORK)

    @Test fun localClassifierRejectsMixedOrSensitiveDialogs() {
        assertEquals(DialogReview.NETWORK,DialogReview.detect(listOf("通信エラー","再試行"),false))
        assertEquals(DialogReview.REWARD,DialogReview.detect(listOf("已領取","OK"),true))
        assertEquals(DialogReview.ANNOUNCEMENT,DialogReview.detect(listOf("お知らせ"),true))
        assertEquals(DialogReview.UNKNOWN,DialogReview.detect(listOf("公告","重试"),true))
        assertEquals(DialogReview.PROTECTED,DialogReview.detect(listOf("输入密码"),true))
        assertNull(DialogReview.detect(listOf("公告"),false))
    }

    @Test fun dialogAnalysisOnlySendsFlagsAndCannotOrderActions() {
        val payload=report.payload().toString()
        assertTrue("NETWORK" in payload)
        for(word in listOf("邮件","昵称","确定","私人自定义","123","image_url","领取")) assertFalse(word in payload)
        assertEquals(Advice.CONNECTION,report.parse("""{"advice":"CONNECTION"}"""))
        assertThrows(InvalidSuggestion::class.java){report.parse("""{"advice":"WAIT"}""")}
        assertThrows(InvalidSuggestion::class.java){report.parse("""{"advice":"DIALOG","step":3}""")}
        assertNull(report.proposedTimeout())
    }

    @Test fun uncertainStateRemainsManual() {
        assertFalse(report.copy(dialog=DialogReview.PROTECTED).canSend)
        assertFalse(report.copy(observed=listOf("登录")).canSend)
        assertEquals(Advice.RESULT,report.copy(pending=true).local)
        assertFalse(report.copy(disconnected=true).canSend)
    }
}

package com.konpaku.autoapp.engine

import com.konpaku.autoapp.ai.Suggestions
import org.junit.Assert.*
import org.junit.Test

class AttendanceCaptionTest {
    @Test fun awayFromAnIconOnlyUnambiguousAttendanceCopyIsContext() {
        val words=listOf("累计登录 8 天，即可获得奖励","登录即领","連續登入３天")
        assertTrue(Suggestions.privateScreen(words))
        assertFalse(Suggestions.privateScreen(words.map(::iconContext)))
        assertTrue(words.all(Safety::blocked))
    }

    @Test fun actualLoginOrBillingTextStillRequiresManualReview() {
        listOf("请登录","账号登录","登录即领验证码","累计登录8天后请重新登录","累计登录8天后购买","请输入密码")
            .forEach { assertTrue(Suggestions.privateScreen(listOf(iconContext(it)))) }
    }
}

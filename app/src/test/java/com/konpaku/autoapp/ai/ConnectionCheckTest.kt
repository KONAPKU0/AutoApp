package com.konpaku.autoapp.ai

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ConnectionCheckTest {
    @Test fun noCredentialsNoRequest() {
        val probe = ConnectionCheck()
        val result = requireNotNull(probe.run(false) { fail("Unexpected connection") })
        assertFalse(result.success)
        assertTrue(result.display.contains("请先保存"))
    }

    @Test fun duplicateTapDoesNotIssueAnotherRequestAndClearResetsStatus() {
        val probe = ConnectionCheck()
        var calls = 0
        val result = requireNotNull(probe.run(true) {
            calls++
            assertEquals(CheckState.Running, probe.status.value)
            assertNull(probe.run(true) { calls++ })
            probe.reset()
            assertEquals(CheckState.Running, probe.status.value)
        })
        assertEquals(1, calls)
        assertTrue(result.success)
        assertTrue(result.elapsedMs >= 0L)
        assertEquals(result, probe.status.value)
        probe.reset()
        assertEquals(CheckState.Idle, probe.status.value)
    }

    @Test fun failureIsSanitizedAndNeverRetried() {
        val probe = ConnectionCheck()
        val privateData = "secret-that-must-not-be-in-output"
        val failures = listOf(
            DeepSeekHttpError(401) to "401",
            DeepSeekHttpError(402) to "余额",
            DeepSeekHttpError(429) to "频繁",
            DeepSeekHttpError(503) to "不可用",
            UnknownHostException(privateData) to "解析",
            SSLException(privateData) to "安全连接",
            SocketTimeoutException(privateData) to "超时",
            IOException(privateData) to "网络",
            InvalidSuggestion() to "建议",
            IllegalArgumentException(privateData) to "配置"
        )
        var attempts = 0
        for ((error, expected) in failures) {
            val result = requireNotNull(probe.run(true) {
                attempts++
                throw error
            })
            assertFalse(result.success)
            assertTrue(result.display.contains(expected))
            assertFalse(result.display.contains(privateData))
        }
        assertEquals(failures.size, attempts)
    }

    @Test fun canceledProbeDoesNotReportSuccess() {
        val probe = ConnectionCheck()
        assertThrows(CancellationException::class.java) {
            probe.run(true) { throw CancellationException() }
        }
        assertEquals(CheckState.Idle, probe.status.value)
    }

    @Test fun completionMustBeFinishedAndContainText() {
        fun choice(content: String, reason: String = "stop") =
            """{"choices":[{"finish_reason":"$reason","message":{"content":$content}}]}"""
        assertEquals("{}", completionText(choice("\"{}\"")))
        for (body in listOf(
            "invalid", "{}", choice("null"), choice("123"), choice("\"  \""), choice("\"{}\"","length")
        )) {
            assertThrows(InvalidSuggestion::class.java) { completionText(body) }
        }
    }
}

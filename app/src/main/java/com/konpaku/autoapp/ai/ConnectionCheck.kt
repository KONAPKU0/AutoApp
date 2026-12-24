package com.konpaku.autoapp.ai

import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class DeepSeekHttpError(val code: Int) : IOException()
internal class InvalidSuggestion : Exception()

/** Never let provider error bodies or parser exceptions escape into UI and diagnostic logs. */
internal fun completionText(envelope: String): String {
    try {
        val choice = Json.parseToJsonElement(envelope).jsonObject.getValue("choices").jsonArray.single().jsonObject
        check(choice.getValue("finish_reason").jsonPrimitive.content == "stop")
        val result = choice.getValue("message").jsonObject.getValue("content").jsonPrimitive
        check(result.isString && result.content.isNotBlank() && result.content.length <= 16_384)
        return result.content
    } catch (_: Exception) {
        throw InvalidSuggestion()
    }
}

internal sealed interface CheckState {
    data object Idle : CheckState
    data object Running : CheckState
    data class Done(val success: Boolean, val message: String, val elapsedMs: Long) : CheckState {
        val display get() = message + " · " + elapsedMs + " ms"
    }
}

/** One in-flight probe per application, including navigation away from and back to Settings. */
internal class ConnectionCheck {
    private val state = MutableStateFlow<CheckState>(CheckState.Idle)
    val status = state.asStateFlow()

    fun reset() {
        val previous = state.value
        if (previous is CheckState.Done) state.compareAndSet(previous, CheckState.Idle)
    }

    fun run(configured: Boolean, request: () -> Unit): CheckState.Done? {
        val previous = state.value
        if (previous == CheckState.Running || !state.compareAndSet(previous, CheckState.Running)) return null
        val start = System.nanoTime()
        fun result(success: Boolean, message: String) = CheckState.Done(
            success, message, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        )
        val done = try {
            if (!configured) result(false, "请先保存 API Key")
            else {
                request()
                result(true, "DeepSeek 测试通过，图文请求与脚本建议校验成功")
            }
        } catch (e: CancellationException) {
            state.value = CheckState.Idle
            throw e
        } catch (e: Exception) {
            result(false, "测试失败 · " + failure(e))
        }
        state.value = done
        return done
    }

    private fun failure(e: Exception): String = when (e) {
        is RequestLimit -> "今日请求额度已用完或未能记录用量"
        is DeepSeekHttpError -> "HTTP ${e.code} · " + when (e.code) {
            401 -> "密钥无效，请检查后重新保存"
            402 -> "账户余额不足"
            403 -> "没有访问权限"
            429 -> "请求过于频繁，请稍后再试"
            400, 422 -> "接口不接受本次图文请求"
            in 500..599 -> "服务暂时不可用"
            else -> "接口未接受请求"
        }
        is InvalidSuggestion -> "未收到有效的脚本建议"
        is UnknownHostException -> "无法解析服务地址，请检查网络"
        is InterruptedIOException -> "连接或响应超时"
        is SSLException -> "安全连接失败，请检查网络或系统时间"
        is IOException -> "网络异常，请检查连接"
        is java.security.GeneralSecurityException -> "无法解密，请重新保存密钥"
        else -> "请检查本地配置后重试"
    }
}

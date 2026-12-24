// Adapted from MAA-Meow remote/internal/WakeKeyguardSupport.kt (AGPL-3.0). Diagnostics omitted.
package com.konpaku.autoapp.device.wake

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

internal enum class DismissEvent(val label: String) {
    ERROR("error"),
    SUCCEEDED("succeeded"),
    CANCELLED("cancelled"),
}

/**
 * 框架侧 IKeyguardDismissCallback 的手工 Binder 代理
 * 避免引入隐藏类副本；仅记录事件，供冷唤醒期间识别被系统取消/报错的 dismissKeyguard
 */
internal class KeyguardDismissWatcher(
    private val onEvent: (DismissEvent) -> Unit,
) {
    private val last = AtomicReference<DismissEvent?>(null)
    private val retryable = AtomicReference<DismissEvent?>(null)

    val lastEvent: DismissEvent? get() = last.get()

    /** 取走并清空一次可重试的失败回调（error / cancelled），避免重复触发 */
    fun consumeRetryable(): DismissEvent? = retryable.getAndSet(null)

    private val binder = object : Binder() {
        init {
            attachInterface(null, DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            val event = when (code) {
                txError -> DismissEvent.ERROR
                txSucceeded -> DismissEvent.SUCCEEDED
                txCancelled -> DismissEvent.CANCELLED
                else -> return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(DESCRIPTOR)
            record(event)
            return true
        }
    }

    val proxy: Any? = runCatching {
        val iface = Class.forName(DESCRIPTOR)
        Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "KeyguardDismissWatcher"
                else -> null
            }
        }
    }.getOrNull()

    private fun record(event: DismissEvent) {
        last.set(event)
        if (event == DismissEvent.ERROR || event == DismissEvent.CANCELLED) {
            retryable.set(event)
        }
        onEvent(event)
    }

    private companion object {
        const val DESCRIPTOR = "com.android.internal.policy.IKeyguardDismissCallback"

        private val stubClass: Class<*>? = runCatching { Class.forName("$DESCRIPTOR\$Stub") }.getOrNull()

        private fun resolveTx(fieldName: String, fallback: Int): Int = runCatching {
            val field = stubClass?.getDeclaredField(fieldName) ?: return fallback
            field.isAccessible = true
            field.getInt(null)
        }.getOrDefault(fallback)

        val txError: Int = resolveTx("TRANSACTION_onDismissError", IBinder.FIRST_CALL_TRANSACTION)
        val txSucceeded: Int = resolveTx("TRANSACTION_onDismissSucceeded", IBinder.FIRST_CALL_TRANSACTION + 1)
        val txCancelled: Int = resolveTx("TRANSACTION_onDismissCancelled", IBinder.FIRST_CALL_TRANSACTION + 2)
    }
}

internal enum class SettleOutcome {
    READY_TO_INJECT,
    ALREADY_UNLOCKED,
    UNSUPPORTED,
}

/**
 * 等待 bouncer 就绪：期间提前解锁立刻放行，收到 dismissKeyguard 取消/报错时最多补请求一次
 * 不重试 PIN 注入，避免连续输错触发系统锁定
 */
internal fun awaitBouncerReady(
    initialSettleMs: Long,
    maxTotalMs: Long,
    pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    redismissDelayMs: Long = 300L,
    retrySettleMs: Long = 1_200L,
    clockMs: () -> Long = SystemClock::elapsedRealtime,
    sleep: (Long) -> Unit = Thread::sleep,
    isKeyguardLocked: () -> Boolean?,
    consumeRetryableDismiss: () -> DismissEvent?,
    retryDismiss: () -> Boolean,
    onRetry: (DismissEvent, Boolean) -> Unit,
): SettleOutcome {
    val startMs = clockMs()
    val hardDeadline = startMs + maxTotalMs.coerceAtLeast(0L)
    var targetMs = (startMs + initialSettleMs.coerceAtLeast(0L)).coerceAtMost(hardDeadline)
    var retried = false

    while (true) {
        when (isKeyguardLocked()) {
            false -> return SettleOutcome.ALREADY_UNLOCKED
            null -> return SettleOutcome.UNSUPPORTED
            true -> Unit
        }

        val failedEvent = consumeRetryableDismiss()
        if (failedEvent != null && !retried) {
            retried = true
            val pause = redismissDelayMs.coerceAtMost((hardDeadline - clockMs()).coerceAtLeast(0L))
            if (pause > 0L) sleep(pause)
            when (isKeyguardLocked()) {
                false -> return SettleOutcome.ALREADY_UNLOCKED
                null -> return SettleOutcome.UNSUPPORTED
                true -> Unit
            }
            val ok = retryDismiss()
            onRetry(failedEvent, ok)
            if (ok) {
                targetMs = (clockMs() + retrySettleMs).coerceAtMost(hardDeadline)
            }
        }

        val remaining = targetMs - clockMs()
        if (remaining <= 0L) break
        sleep(minOf(pollIntervalMs, remaining))
    }

    return when (isKeyguardLocked()) {
        false -> SettleOutcome.ALREADY_UNLOCKED
        null -> SettleOutcome.UNSUPPORTED
        true -> SettleOutcome.READY_TO_INJECT
    }
}

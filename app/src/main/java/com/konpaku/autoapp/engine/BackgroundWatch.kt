package com.konpaku.autoapp.engine

/** No screenshot, app name, step text or wall-clock timestamp enters the report.
 * Only compare samples inside a continuous, unpaused background interval. */
internal class BackgroundWatch {
    private var previous = -1L
    private var uptime = 0L
    private var frames = 0L
    private var changed = 0L
    private var ticks = 0
    private var span = 0L
    private var longestDelay = 0L
    private var longestSleep = 0L
    private var read = 0L
    private var lastRead = 0L
    private var lastChange = 0L
    private var changes = 0L

    fun sample(now:Long, awake:Long, total:Long, revision:Long): String {
        if (previous < 0L) {
            lastRead = now
            lastChange = now
        } else {
            val interval = (now - previous).coerceAtLeast(0)
            val elapsedAwake = (awake - uptime).coerceIn(0,interval)
            val sleep = interval - elapsedAwake
            longestDelay = maxOf(longestDelay,elapsedAwake)
            longestSleep = maxOf(longestSleep,sleep)
            ticks++
            span += interval
            if (total > frames) {
                read += total - frames
                lastRead = now
            }
            if (revision > changed) {
                changes += revision - changed
                lastChange = now
            }
        }
        frames = total
        changed = revision
        previous = now
        uptime = awake
        return buildString {
            append("后台 ${span/1000} 秒 · 读图 $read 次 · 画面变化 $changes 次")
            when {
                longestDelay >= 15000 -> append(" · 调度间隔最长 ${longestDelay/1000} 秒，可能有主线程阻塞或系统暂停")
                longestSleep >= 15000 -> append(" · 设备曾休眠 ${longestSleep/1000} 秒")
                now - lastRead >= 15000 -> append(" · ${(now-lastRead)/1000} 秒未读图，等待步骤也可能出现")
                read >= 2 && now - lastChange >= 15000 -> append(" · 画面数据持续相同，无法据此判断游戏卡死")
                ticks >= 2 -> append(" · 调度连续")
                else -> append(" · 采样中")
            }
        }
    }
}

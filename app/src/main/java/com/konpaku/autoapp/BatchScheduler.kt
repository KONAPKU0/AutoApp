package com.konpaku.autoapp

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.konpaku.autoapp.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val RUN_SCHEDULE = "com.konpaku.autoapp.RUN_SCHEDULE"
private const val QUEUE_ALERTS = "batch_results"
private const val PROBE_ALARM = "com.konpaku.autoapp.TEST_REMINDER"

class BatchAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val scheduler = (context.applicationContext as AutoApp).scheduler
        when (intent.action) {
            PROBE_ALARM -> scheduler.receiveTest()
            RUN_SCHEDULE -> scheduler.deliver(intent.data?.lastPathSegment)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> scheduler.restore(force = true)
        }
    }
}

/**
 * The manifest receiver is private. Only a one-shot, persisted and current request may start
 * a service. Boot, time changes and permission grants merely re-register future alarms.
 * All mutations run on the main thread in the app process.
 */
internal class BatchScheduler(private val host: AutoApp) {
    private val prefs = host.getSharedPreferences("timed_batch",Context.MODE_PRIVATE)
    private val alarm = host.getSystemService(AlarmManager::class.java)
    private val notifications = host.getSystemService(NotificationManager::class.java)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    var ticket by mutableStateOf(runCatching {
        json.decodeFromString<AlarmTicket>(prefs.getString("ticket",null) ?: "{}")
    }.getOrDefault(AlarmTicket()))
        private set
    var latest by mutableStateOf(prefs.getString("latest","").orEmpty())
        private set
    var issue by mutableStateOf("")
        private set
    private var pending: AlarmTicket? = null
    var probeMessage by mutableStateOf("")
        private set

    /** A disposable, inexact alarm. It cannot enter the game's service or consume a real slot. */
    fun testReminder() {
        probeMessage = try {
            check(alertsAllowed)
            val intent=Intent(host,BatchAlarmReceiver::class.java).setAction(PROBE_ALARM)
            val test=PendingIntent.getBroadcast(host,45,intent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,System.currentTimeMillis()+10_000L,test)
            "已登记单次提醒，约 10 秒后通知，系统省电时可能延迟。不启动游戏。"
        } catch (_:Exception) { "未能登记测试提醒，请检查通知和系统后台设置。" }
    }

    fun reportUnlockTest(result:String) {
        probeMessage = result
        report("定时解锁测试",result,false,46)
    }

    fun receiveTest() {
        probeMessage = if(alertsAllowed) "已收到测试闹钟，已请求显示通知。" else "已收到测试闹钟，但通知已关闭。"
        report("托管提醒测试","定时接收正常，没有启动游戏。",false,45)
    }

    val exactAllowed get() = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
    val alertsAllowed get() = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(QUEUE_ALERTS)?.importance != NotificationManager.IMPORTANCE_NONE
    val readyForAuto get() = alertsAllowed &&
        notifications.getNotificationChannel("session")?.importance != NotificationManager.IMPORTANCE_NONE

    private fun operation(id: String, flags: Int): PendingIntent? {
        val intent = Intent(host,BatchAlarmReceiver::class.java).setAction(RUN_SCHEDULE)
            .setData(Uri.parse("autoapp://batch/$id"))
        return PendingIntent.getBroadcast(host, 0, intent, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun arm(t: AlarmTicket) {
        if (t.id.isEmpty()) return
        val intent = requireNotNull(operation(t.id, PendingIntent.FLAG_UPDATE_CURRENT))
        if (t.exact && exactAllowed) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,t.alarmAt,intent)
        else if (!t.exact) alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,t.alarmAt,intent)
        else error("精确闹钟未授权，请重新设置")
    }

    private fun replace(next: AlarmTicket): Boolean {
        val old = ticket
        return try {
            // Commit before starting anything. Replayed intents cannot consume this slot twice.
            check(prefs.edit().putString("ticket",json.encodeToString(next)).commit())
            ticket = next
            if (old.id.isNotBlank()) operation(old.id,PendingIntent.FLAG_NO_CREATE)?.let {
                alarm.cancel(it)
                it.cancel()
            }
            arm(next)
            issue = ""
            true
        } catch (_: Exception) {
            issue = "定时任务保存或登记失败，请检查权限后重新设置。"
            false
        }
    }

    fun configure(rule: BatchSchedule): Boolean {
        if (rule.mode == ScheduleMode.AUTO && (!exactAllowed || !readyForAuto)) {
            issue = "请先开启任务通知和闹钟权限"
            return false
        }
        if (rule.mode == ScheduleMode.REMIND && !alertsAllowed) {
            issue = "请先开启通知"
            return false
        }
        pending = null
        return replace(ticket.plan(rule,Instant.now(),ZoneId.systemDefault(),exactAllowed))
    }

    fun scheduleBranches(grant: AlarmTicket, runs: List<BatchRun>) {
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        if (grant.rule.mode != ScheduleMode.AUTO || grant.rule != ticket.rule ||
            grant.zoneId != zone.id || !exactAllowed || !readyForAuto) return
        val state = host.ledger.snapshot.value
        val fresh = state.records.mapNotNull { event ->
            val run = runs.singleOrNull { it.runId == event.runId && it.plan.id == event.planId &&
                state.setting(it.plan.game).dateAt(now) == it.date } ?: return@mapNotNull null
            event.wake()?.let { wake ->
                // An earlier slot can mature while a later game is still active.
                wake.includeChildren(run,event.isLaunch)
                    .copy(at=maxOf(wake.at,now.plusSeconds(5).toEpochMilli()))
            }
        }
        if (fresh.isEmpty()) return
        val future = ticket.wakes.filter { wake -> state.records.any { it.runId == wake.source &&
            it.planId == wake.plan && it.partId == wake.part && it.wake() != null } }
        val next = ticket.copy(wakes=(fresh+future).distinctBy { it.plan to it.part })
        // Preserve a pending busy-slot retry. Its alarm will re-plan the queued branch checks.
        if (ticket.retryAt > 0 || ticket.alarmAt <= now.toEpochMilli()) replace(next)
        else replace(next.plan(next.rule,now,zone,exactAllowed))
    }

    fun restore(force: Boolean = false) {
        val old = ticket
        if (old.rule.mode == ScheduleMode.OFF) return
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val exact = old.rule.mode == ScheduleMode.AUTO && exactAllowed
        if (!force && old.zoneId == zone.id && old.exact == exact && old.id.isNotBlank()) {
            if (old.alarmAt > now.toEpochMilli()) {
                // Re-arm even after a force-stop cleared the platform alarm.
                if (runCatching { arm(old) }.isSuccess) { issue = ""; return }
            } else if (now.toEpochMilli() - old.alarmAt < maxOf(600_000L,old.rule.catchUpMinutes*60_000L) &&
                operation(old.id,PendingIntent.FLAG_NO_CREATE) != null) return
        }
        replace(old.plan(old.rule,now,zone,exactAllowed))
    }

    fun deliver(token: String?) {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val current = ticket
        val decision = current.decision(token,now,zone,exactAllowed)
        if (decision == AlarmDecision.IGNORE) return
        if (decision == AlarmDecision.REPLAN) { restore(force = true); return }
        if (decision == AlarmDecision.RUN && readyForAuto && pending == null && !host.availableForSchedule) {
            current.whenIdle(now,zone)?.let { retry ->
                if (replace(retry)) {
                    if (current.retryAt == 0L) report("定时托管等待空闲","按设置在计划后 ${current.rule.catchUpMinutes} 分钟内补跑")
                } else report("补跑登记失败", issue)
                return
            }
        }
        val day = if (current.branchOnly) current.consumedDay
            else Instant.ofEpochMilli(current.due).atZone(zone).toLocalDate().toString()
        if (!replace(current.plan(current.rule,now,zone,exactAllowed,day))) {
            report("定时托管未启动",issue)
            return
        }
        when (decision) {
            AlarmDecision.MISSED -> report("错过定时任务", "本次不补跑，请手动继续未完成的任务")
            AlarmDecision.REMIND -> report("托管提醒",
                if (current.rule.mode == ScheduleMode.AUTO) "精确闹钟未授权，请手动启动托管"
                else "到计划时间了，点开后可继续未完成的任务")
            AlarmDecision.RUN -> when {
                !readyForAuto -> report("定时托管未启动","任务通知不可用，请手动检查")
                !host.availableForSchedule || pending != null -> report("定时托管已跳过","当前正在使用游戏、编辑或执行任务")
                else -> {
                    pending = current
                    try {
                        checkNotNull(host.startForegroundService(Intent(host,RunService::class.java)
                            .setAction(RUN_SCHEDULE).putExtra("ticket",current.id)))
                    } catch (_: Exception) {
                        pending = null
                        report("系统限制后台启动","打开 AutoApp 后可继续未完成的任务")
                    }
                }
            }
            else -> Unit
        }
    }

    // No recovery of unclaimed service starts after process death or setting changes.
    fun claim(id: String?): AlarmTicket? {
        val t = pending?.takeIf { it.id == id } ?: return null
        pending = null
        return t.takeIf { stillValid(t) }
    }

    fun stillValid(t: AlarmTicket) = ticket.rule == t.rule && readyForAuto &&
        t.decision(t.id,Instant.now(),ZoneId.systemDefault(),exactAllowed) == AlarmDecision.RUN

    @SuppressLint("MissingPermission")
    fun report(title: String, message: String, scheduled: Boolean = true, notificationId:Int=43) {
        val detail = message.lineSequence().first().take(160)
        if (scheduled) {
            latest = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.now()) +
                " · $title · $detail"
            prefs.edit().putString("latest",latest).apply()
        }
        if (!alertsAllowed) return
        runCatching {
            notifications.createNotificationChannel(NotificationChannel(QUEUE_ALERTS,"托管结果与提醒",
                NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(host,43,Intent(host,MainActivity::class.java)
                .putExtra("openBatch",true),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(host,QUEUE_ALERTS)
                .setSmallIcon(R.drawable.notif).setContentIntent(open).setAutoCancel(true)
                .setContentTitle(title).setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setVisibility(Notification.VISIBILITY_PRIVATE).build()
            notifications.notify(notificationId,notification)
        }
    }
}

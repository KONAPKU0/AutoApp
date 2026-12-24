package com.konpaku.autoapp.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.BatchSchedule
import com.konpaku.autoapp.data.ScheduleMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun Instant.localStamp(): String = DateTimeFormatter.ofPattern("M月d日 E HH:mm", Locale.SIMPLIFIED_CHINESE)
    .withZone(ZoneId.systemDefault()).format(this)

@Composable
internal fun ScheduleCard(host:AutoApp, ready:Boolean, selected:Int, now:Instant) {
    val scheduler = host.scheduler
    val plan = scheduler.ticket
    val rule = plan.rule
    val owner = LocalContext.current as ComponentActivity
    var editing by remember { mutableStateOf(false) }
    var exact by remember { mutableStateOf(scheduler.exactAllowed) }
    var alerts by remember { mutableStateOf(scheduler.alertsAllowed) }
    var autoAlerts by remember { mutableStateOf(scheduler.readyForAuto) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exact = scheduler.exactAllowed
                alerts = scheduler.alertsAllowed
                autoAlerts = scheduler.readyForAuto
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val current = when {
        rule.mode == ScheduleMode.OFF -> "未开启"
        scheduler.issue.isNotEmpty() -> scheduler.issue
        !alerts || (rule.mode == ScheduleMode.AUTO && !autoAlerts) -> "通知权限已关闭，无法自动执行"
        rule.mode == ScheduleMode.AUTO && !plan.exact -> "闹钟未授权，暂时只提醒"
        else -> rule.mode.label
    }
    Surface(color=MaterialTheme.colorScheme.surface,shape=RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("定时托管 · $current",style=MaterialTheme.typography.titleMedium)
                    if (plan.due>0 && scheduler.issue.isEmpty()) Text((if (plan.branchOnly) "下次分支重查 " else "下次 ")+Instant.ofEpochMilli(plan.alarmAt).localStamp(),
                        style=MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled=ready,onClick={editing=true}) { Text("定时设置") }
            }
            if (scheduler.latest.isNotBlank()) Text(scheduler.latest,
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(Modifier.padding(top=8.dp))
            ScheduledPinSection(host,ready,rule.mode==ScheduleMode.AUTO)
        }
    }
    if (!editing) return
    var mode by remember { mutableStateOf(rule.mode) }
    var hour by remember { mutableIntStateOf(rule.hour) }
    var minute by remember { mutableIntStateOf(rule.minute) }
    var catchUp by remember { mutableIntStateOf(rule.catchUpMinutes) }
    var days by remember { mutableStateOf(rule.days) }
    var error by remember { mutableStateOf("") }
    fun settings(intent:Intent) {
        runCatching { owner.startActivity(intent) }.onFailure { error="请从手机系统设置中打开相应权限" }
    }
    val candidate = days.takeIf { it.isNotEmpty() }?.let { BatchSchedule(mode,hour,minute,it,catchUp) }
    val canSave = mode == ScheduleMode.OFF || (candidate != null && alerts &&
        (mode != ScheduleMode.AUTO || (exact && autoAlerts && selected > 0)))
    AlertDialog(onDismissRequest={editing=false},title={Text("定时托管")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            ScheduleMode.entries.forEach { option ->
                Row(Modifier.fillMaxWidth().clickable { mode=option;error="" }.heightIn(min=42.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(mode==option,null)
                    Text(option.label,Modifier.padding(start=12.dp))
                }
            }
            if (mode != ScheduleMode.OFF) {
                HorizontalDivider()
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("手机时间",Modifier.weight(1f))
                    OutlinedButton(onClick={
                        TimePickerDialog(owner,{ _,h,m -> hour=h;minute=m },hour,minute,true).show()
                    }) { Text(String.format(Locale.ROOT,"%02d:%02d",hour,minute)) }
                }
                for (group in (1..7).chunked(4)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        group.forEach { d ->
                            FilterChip(selected=d in days, onClick={
                                days = if (d in days) days-d else days+d
                            }, label={Text("周"+"一二三四五六日"[d-1])}, modifier=Modifier.weight(1f))
                        }
                        if (group.size==3) TextButton(onClick={days=(1..7).toSet()},
                            modifier=Modifier.weight(1f),contentPadding=PaddingValues(0.dp)){Text("每天")}
                    }
                }
                val next = candidate?.let { plan.plan(it,now,ZoneId.systemDefault(),exact) }
                if (next!=null) Text("下次 "+Instant.ofEpochMilli(next.due).localStamp(),
                    style=MaterialTheme.typography.titleSmall)
                else Text("请至少选择一天",color=MaterialTheme.colorScheme.error)
                if (mode==ScheduleMode.AUTO) {
                    Text("到点按托管页的勾选和顺序继续未完成任务。当前已选 $selected 个流程，日期按各游戏刷新时间判断。",
                        style=MaterialTheme.typography.bodySmall)
                    Text("如需在锁屏时自动输入数字 PIN，请保存后在「定时托管」卡片单独设置。测试提醒不会触发解锁。",
                        style=MaterialTheme.typography.bodySmall)
                    if (selected==0) Text("请先在托管页勾选流程",color=MaterialTheme.colorScheme.error)
                    Text("到点忙碌时，空闲后补跑")
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(0,30,60,120).forEach { m ->
                            FilterChip(catchUp==m,{catchUp=m},{Text(if (m==0) "关闭" else "${m}分")})
                        }
                    }
                    Text("按原定时间计算，跨自然日失效。仅在尚未启动时补跑，重查游戏日和剩余任务。请保持 Shizuku 可用。",
                        style=MaterialTheme.typography.bodySmall)
                    if (!exact && Build.VERSION.SDK_INT >= 31) {
                        Text("自动运行需要闹钟权限，也可选择仅提醒。")
                        TextButton(onClick={settings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:"+owner.packageName)))}) { Text("允许闹钟和提醒") }
                    }
                } else {
                    Text("仅推送通知，不会启动游戏。系统省电时可能延迟。",style=MaterialTheme.typography.bodySmall)
                }
                if (!alerts || (mode==ScheduleMode.AUTO && !autoAlerts)) {
                    TextButton(onClick={settings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,owner.packageName))}) { Text("开启任务和结果通知") }
                } else {
                    TextButton(onClick={ scheduler.testReminder() }) {
                        Text("测试定时提醒（不启动游戏）")
                    }
                    if(scheduler.probeMessage.isNotEmpty()) Text(scheduler.probeMessage,
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                }
            } else Text("关闭后会取消下一次提醒或运行，不影响手动托管。")
            if (error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
        }
    }, confirmButton={
        Button(enabled=ready && canSave,onClick={
            val save = if (mode == ScheduleMode.OFF) rule.copy(mode=mode) else candidate ?: return@Button
            if (scheduler.configure(save)) {
                editing=false
                host.notice = if(mode==ScheduleMode.OFF) "定时托管已关闭" else "已保存定时托管"
            } else error = scheduler.issue
        }) { Text("保存") }
    }, dismissButton={ TextButton(onClick={ editing=false }) { Text("取消") } })
}

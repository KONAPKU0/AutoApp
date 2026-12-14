package com.konpaku.autoapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.canAssist
import com.konpaku.autoapp.engine.requireHelper

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Switch(checked, change)
    }
}

@Composable
internal fun ScriptRecovery(host: AutoApp, script: Script) {
    var open by remember { mutableStateOf(false) }
    Surface(onClick = { open = true }, enabled = !host.active && host.busy.isEmpty(),
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(if (script.recovery.maxMinutes == 0) "异常处理" else "异常处理 · ${script.recovery.maxMinutes} 分钟",
                Modifier.weight(1f))
            Text(script.recovery.mode.title, color=MaterialTheme.colorScheme.primary)
        }
    }
    if (!open) return
    var policy by remember { mutableStateOf(script.recovery) }
    var minutes by remember { mutableStateOf(policy.maxMinutes.takeIf { it > 0 }?.toString().orEmpty()) }
    val budget = if (minutes.isEmpty()) 0 else minutes.toIntOrNull()
    val close = { open = false }
    AlertDialog(onDismissRequest=close,title={Text("脚本异常处理")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("仅处理目标查找超时。遇到验证、付费或点击结果不明时会暂停。重跑前会检查已执行的操作。",
                style=MaterialTheme.typography.bodySmall)
            FailureMode.entries.forEach { mode ->
                Row(Modifier.fillMaxWidth().clickable { policy=policy.copy(mode=mode) },
                    verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(policy.mode==mode, null, Modifier.padding(12.dp))
                    Text(mode.title)
                }
            }
            if(policy.mode in listOf(FailureMode.RETRY, FailureMode.HOME_RETRY, FailureMode.RESTART)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("最多尝试",Modifier.weight(1f))
                    (1..3).forEach { n ->
                        FilterChip(policy.limit==n,{policy=policy.copy(limit=n)},{Text("$n")})
                    }
                }
            }
            Toggle("每轮结束后回到主页",policy.returnHome) { policy=policy.copy(returnHome=it) }
            Toggle("在本机保留失败画面",policy.keepFailure) { policy=policy.copy(keepFailure=it) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            OutlinedTextField(minutes, { minutes = it.filter { c -> c in '0'..'9' } },
                Modifier.fillMaxWidth(), label = { Text("脚本最长运行时间（分钟）") },
                placeholder = { Text("留空或 0 表示不限") }, singleLine = true, isError = budget == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Text(if (budget == null) "请输入有效的分钟数" else
                "同一位置的所有轮次、重试和恢复共用时限，暂停不计时。到时停止整个队列，已操作的任务需核实。",
                style = MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=budget != null,onClick={
        if ((policy.returnHome || policy.mode in listOf(FailureMode.HOME_RETRY,FailureMode.HOME_SKIP)) &&
            !host.store.assist(script.game).ready) host.notice="请先在游戏预览中点「设为主页」"
        else host.saveEdit(script.copy(recovery=policy.copy(maxMinutes = requireNotNull(budget))))
        close()
    }) { Text("保存") }},dismissButton={TextButton(onClick=close){Text("取消")}})
}

@Composable
internal fun ScriptPicker(label:String, options:List<Script>, id:String, change:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth()) {
            Text(label+" · "+(options.find { it.id==id }?.name ?: if(id.isEmpty()) "未指定" else "请重新选择"))
        }
        DropdownMenu(open,{open=false}) {
            DropdownMenuItem(text={Text("不指定")},onClick={change("");open=false})
            options.forEach { s ->
                DropdownMenuItem(text={Text(s.name)},onClick={change(s.id);open=false})
            }
        }
    }
}

@Composable
internal fun GameRecovery(host: AutoApp, game: Game, close: () -> Unit) {
    val options = host.scripts.filter { it.game.compatibleWith(game) && it.canAssist() }
    var cfg by remember(game) { mutableStateOf(host.store.assist(game)) }
    var editing by remember(game) { mutableIntStateOf(-1) }
    var issue by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest=close,title={Text("主页与弹窗")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(game.name+" · "+game.width+" × "+game.height,style=MaterialTheme.typography.labelLarge)
            Text(if (cfg.ready) "主页标志 · "+cfg.anchors.joinToString("、") { it.text }
                else "在游戏主页打开预览浮标，点「设为主页」保存识别标志。")
            if(cfg.ready) {
                Toggle("流程每轮结束时确认主页",cfg.betweenParts) { cfg=cfg.copy(betweenParts=it) }
                ScriptPicker("回到主页",options,cfg.returnId) { cfg=cfg.copy(returnId=it) }
            }
            Text("可选用独立录制的短脚本，最多 12 步，仅含带区域的图文点击和等待。请只选择安全的返回或关闭操作。",
                style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("弹窗库 · ${cfg.popups.size}",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton(enabled=cfg.popups.size<32,onClick={editing=cfg.popups.size}) { Text("添加规则") }
            }
            Text("按标题精确匹配。普通规则每份脚本执行一次，网络重试最多三次。登录验证、更新、支付和未确认的操作需人工处理。",
                style=MaterialTheme.typography.bodySmall)
            cfg.popups.forEachIndexed { i,r ->
                val helper=options.find { it.id==r.scriptId }
                val valid=remember(helper,r) { r.kind==PopupKind.MANUAL || runCatching { r.requireHelper(helper) }.isSuccess }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { editing=i }) {
                        Text(r.kind.label + if(r.kind==PopupKind.NETWORK) " · 最多 ${r.limit} 次" else "",
                            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                        Text(r.title)
                        Text(when {
                            !valid -> "脚本有变动，请点此重新核对"
                            r.kind==PopupKind.MANUAL -> "暂停并提醒"
                            else -> helper?.name.orEmpty()
                        },style=MaterialTheme.typography.labelSmall,
                            color=if(valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }
                    Switch(r.enabled,{ v -> cfg=cfg.copy(popups=cfg.popups.toMutableList().apply { set(i,r.copy(enabled=v)) }) },
                        enabled=valid || r.enabled)
                    TextButton(onClick={editing=i}) {Text("编辑")}
                }
            }
            if(issue.isNotBlank()) Text(issue,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={ TextButton(enabled=!host.active,onClick={
        runCatching { host.store.saveAssist(game,cfg);close() }.onFailure { issue=it.message.orEmpty() }
    }){Text("保存")} },dismissButton={TextButton(onClick=close){Text("取消")}})
    if(editing>=0) PopupEditor(cfg,editing,options,{editing=-1}) {
        cfg=it
        editing=-1
        issue=""
    }
}

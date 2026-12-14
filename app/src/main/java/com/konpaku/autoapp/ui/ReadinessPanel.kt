package com.konpaku.autoapp.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import com.konpaku.autoapp.DeviceLink
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.inspectDisplay
import com.konpaku.autoapp.device.localCheck
import kotlinx.coroutines.*

@Composable
internal fun ReadinessPanel(host: AutoApp) {
    var open by remember { mutableStateOf(false) }
    val ready = !host.active && host.busy.isBlank() && host.game==null
    OutlinedButton(enabled=ready,onClick={open=true}) { Text("运行前检查") }
    if (!open) return
    val owner=LocalContext.current as ComponentActivity
    val scope=rememberCoroutineScope()
    var packages by remember { mutableStateOf(emptySet<String>()) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<ScreenCheck>()) }
    val working = job != null
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event==Lifecycle.Event.ON_STOP) job?.cancel()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    fun runChecks(launch: Boolean) {
        if (!ready || working || host.active || host.game!=null) return
        results=emptyList()
        val pending = scope.launch(start=CoroutineStart.LAZY) {
            host.checkingDevice = true
            try {
                if (!launch) {
                    progress="本地检查中…"
                    results=localCheck(host)
                } else {
                    progress="正在连接虚拟屏…"
                    val selected=host.games.forCheck(packages)
                    val device=host.link.connect()
                    for (game in selected) {
                        ensureActive()
                        check(!host.active && host.game==null)
                        progress="正在检查 "+game.name
                        val report=inspectDisplay(device,game)
                        results=results+report
                        if (!report.passed) break
                    }
                }
                progress=if (results.all { it.passed }) "检查通过" else "检查未通过，请先处理下方问题"
            } catch (e: CancellationException) {
                progress="检查已取消"
            } catch (_: Exception) {
                progress=if(launch)"未完成，请检查 Shizuku 和游戏状态" else "本地检查失败，请检查识别模型和存储空间"
            } finally { host.checkingDevice=false; job=null }
        }
        job=pending
        pending.start()
    }
    AlertDialog(onDismissRequest={if (!working) open=false},title={Text("运行前检查")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (progress.isNotBlank()) Text(progress,style=MaterialTheme.typography.titleSmall)
                results.forEach {
                    Text((if(it.passed)"✓ " else "× ")+it.title+" · "+it.detail,
                        color=if(it.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
                Text("用内置样例检查识别、回放、备份、修复、断点、录制分支和定时队列。不读取私人录制。",style=MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled=ready && !working,onClick={runChecks(false)}) { Text("本地自检") }
                HorizontalDivider()
                Text("虚拟屏联测",style=MaterialTheme.typography.titleMedium)
                Text("逐个启动游戏，每款最多等待画面 45 秒，检查完关闭虚拟屏。不点击、不保存画面、不计入日常。游戏可能联网，请先退出正在玩的游戏。",style=MaterialTheme.typography.bodySmall)
                host.games.distinctBy { it.pkg }.forEach { game ->
                    val selected=game.pkg in packages
                    Row(Modifier.fillMaxWidth().heightIn(min=44.dp).toggleable(selected,
                        enabled=!working && (selected || packages.size<5),onValueChange={
                            packages=if (it) packages+game.pkg else packages-game.pkg
                        }),verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=selected,onCheckedChange=null)
                        Text(game.name,Modifier.padding(start=10.dp))
                    }
                }
                if (host.link.access!=DeviceLink.Access.READY) Text("请先授权 Shizuku")
            }
        },
        confirmButton={
            if (working) TextButton(onClick={job?.cancel()}){ Text("停止检查") }
            else Button(enabled=ready && packages.isNotEmpty() && host.link.access==DeviceLink.Access.READY,
                onClick={runChecks(true)}) { Text("联测 ${packages.size} 款游戏") }
        },dismissButton={if (!working) TextButton(onClick={open=false}){Text("关闭")}})
}

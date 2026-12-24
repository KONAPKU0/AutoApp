package com.konpaku.autoapp.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.installedVersion
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private fun AutoApp.readableImage(script: Script, file: String): Boolean = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(store.file(script,file).path,bounds)
    bounds.outWidth > 0 && bounds.outHeight > 0
}.getOrDefault(false)

/** Bound to the visible library, with no background job or package broadcast receiver. */
@Composable
internal fun VersionReviewCard(host: AutoApp) {
    val scripts = host.scripts
    if (scripts.isEmpty() || host.active || host.busy.isNotBlank() || host.preparingAlarm || host.configuringBatch) return
    val owner = LocalContext.current as? ComponentActivity
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    val prefs = remember { host.getSharedPreferences("version-review",Context.MODE_PRIVATE) }
    var checks by remember(scripts) { mutableStateOf(emptyList<VersionReview>()) }
    var failed by remember(scripts) { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var adapt by remember(host.game) { mutableStateOf(false) }
    if (adapt) host.game?.let { LayoutDialog(host,it) { adapt=false } }
    var confirm by remember { mutableStateOf<VersionReview?>(null) }
    LaunchedEffect(scripts,refresh) {
        val next = mutableListOf<VersionReview>()
        var errors = false
        for ((pkg,list) in scripts.groupBy { it.game.pkg }) {
            try {
                val (before,report) = withContext(Dispatchers.IO) {
                    val stored = prefs.getString(pkg,null)
                    val previous = stored?.let {
                        runCatching { Json.decodeFromString<VersionMemory>(it) }.getOrNull()
                    } ?: VersionMemory()
                    previous to host.store.reviewUpdate(list,host.installedVersion(pkg),previous,host::readableImage)
                }
                if (report.memory != before) prefs.edit().putString(pkg,Json.encodeToString(report.memory)).apply()
                if (report.scripts.isNotEmpty()) next += report
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { errors = true }
        }
        checks = next
        failed = errors
    }
    if (failed) TextButton({ refresh++ }) { Text("部分游戏版本检查未完成，点此重试") }
    if (checks.isEmpty()) return
    OutlinedCard(Modifier.widthIn(max=680.dp).fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("游戏版本变化 · ${checks.sumOf { it.scripts.size }} 个脚本待复查",
                style=MaterialTheme.typography.titleMedium)
            Text(checks.joinToString("、") { it.game.name },style=MaterialTheme.typography.bodyMedium,maxLines=2)
            FilledTonalButton({ opened=true }) { Text("查看影响并复测") }
        }
    }
    if (!opened) return
    fun inspect(script: Script,address: StepAddress?) {
        if (host.active || host.busy.isNotBlank() || script !in host.scripts) return
        opened = false
        host.updateInspection = script to address
        host.openEditor(script)
    }
    FullEditorDialog({ opened=false }) {
        Row(Modifier.padding(horizontal=16.dp)) {
            Text("更新后复查",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            TextButton({ opened=false }) { Text("关闭") }
        }
        Text("自动检查启用步骤的配置、图片和运行记录。离线复测只看历史画面，当前版本的正常回放才能增加实测记录。",
            style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(horizontal=16.dp))
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            for (report in checks) {
                item {
                    Text("${report.game.name} · 当前版本号 ${report.memory.current} · 曾记录 ${report.memory.previous}",
                        style=MaterialTheme.typography.titleMedium)
                    TextButton({ confirm=report }) { Text("已查看，不再提示这些问题") }
                    if (host.game?.pkg==report.game.pkg) {
                        OutlinedButton({ adapt=true }) { Text("检测虚拟屏当前页的位移") }
                    } else {
                        Text("进入游戏后停在原页面，打开预览控制栏的「改版适配」，可同时核对多个脚本中的按钮位移。",style=MaterialTheme.typography.bodySmall)
                    }
                }
                for ((script,issues) in report.scripts) {
                    item {
                        HorizontalDivider()
                        Text(script.name,style=MaterialTheme.typography.titleMedium)
                        Row {
                            OutlinedButton({ inspect(script,null) }) { Text("离线复测") }
                            TextButton({ opened=false; host.openEditor(script) }) { Text("编辑脚本") }
                        }
                    }
                    items(issues) { issue ->
                        val address = issue.address
                        if (address == null) Text(issue.message,color=MaterialTheme.colorScheme.error)
                        else Surface(onClick={ inspect(script,address) },shape=MaterialTheme.shapes.medium,
                            color=MaterialTheme.colorScheme.surfaceVariant,modifier=Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text("${address.label(script)} · ${address.step(script).name}",style=MaterialTheme.typography.titleSmall)
                                Text(issue.message,style=MaterialTheme.typography.bodySmall)
                                Text("编辑这一步",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
    confirm?.takeIf { it in checks }?.let { report ->
        AlertDialog(onDismissRequest={ confirm=null },title={ Text("隐藏本次提醒？") },
            text={ Text("仅隐藏「${report.game.name}」本次列出的问题，不会标记通过或修改脚本。新问题或版本变化会再次提示。") },
            confirmButton={ TextButton({
                prefs.edit().putString(report.game.pkg,Json.encodeToString(report.acknowledged())).apply()
                confirm=null
                checks=checks-report
                if (checks.isEmpty()) opened=false
                refresh++
            }) { Text("确认隐藏") } },
            dismissButton={ TextButton({ confirm=null }) { Text("取消") } })
    }
}

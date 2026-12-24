package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.installedVersion
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.*

private data class RecordRow(val address: StepAddress, val track: Track, val stale: Boolean,
    val samples: Int, val suggestedMask: Boolean, val timing: Timing) {
    val affected get() = stale || track.unstable
}

@Composable
internal fun StabilityDialog(host: AutoApp, script: Script, close: () -> Unit,
    edit: (StepAddress) -> Unit, inspect: (List<Int>) -> Unit) {
    var rows by remember(script) { mutableStateOf<List<RecordRow>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val ready = !host.active && host.busy.isBlank()
    LaunchedEffect(script) {
        rows = withContext(Dispatchers.IO) {
            val version = host.installedVersion(script.game.pkg)
            val book = Stability(host.store,script,version)
            book.addresses.mapNotNull { address ->
                val step = address.step(script)
                val track = book.track(step)
                if (track.samples.isEmpty()) return@mapNotNull null
                RecordRow(address, track, track.outdated(version), host.store.iconSamples(script,step).size,
                    host.store.recalledIcon(script,step)?.let { it != step.enhance } == true, track.timing(version))
            }.sortedWith(compareByDescending<RecordRow> { it.affected }.thenByDescending { it.timing.slowest })
        }
    }
    val flagged = rows.orEmpty().filter { it.affected }.map { it.address.root }.distinct()
    val changed=remember(rows) { rows.orEmpty().filter { item ->
        item.track.changedOnSameVersion(item.track.samples.lastOrNull()?.version ?: 0L) && !item.stale
    }.distinctBy { it.address.root } }
    val slowest = remember(rows) { rows?.maxByOrNull { it.timing.slowest }?.takeIf { it.timing.slowest >= 2000L } }
    FullEditorDialog(close) {
        Row(Modifier.padding(horizontal = 12.dp),verticalAlignment = Alignment.CenterVertically) {
            Text("运行稳定性", Modifier.weight(1f),style = MaterialTheme.typography.titleLarge)
            if (!rows.isNullOrEmpty()) TextButton(enabled = ready,onClick = { clearing = true }) { Text("清除统计") }
            TextButton(close) { Text("关闭") }
        }
        Text("每条规则最近 20 次 · 包含分支与循环内的点击和等待。可选跳过单列，手动接管和试跑不计入成功。",
            Modifier.padding(horizontal = 16.dp),style = MaterialTheme.typography.bodySmall)
        if (message.isNotEmpty()) Text(message,Modifier.padding(12.dp),color = MaterialTheme.colorScheme.error)
        if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (rows!!.isEmpty()) Text("还没有记录，正常回放后可在这里查看。",Modifier.padding(16.dp))
        if (changed.size>=2) {
            Text("同一版本中有 ${changed.size} 步曾多次成功，最近连续两次找不到目标。请检查遮挡、游戏内更新或布局变化。",Modifier.padding(horizontal=16.dp))
            TextButton({inspect(changed.map { it.address.root })},enabled=ready) { Text("只复测这些目标") }
        }
        if (flagged.isNotEmpty()) Button({ inspect(flagged) }, Modifier.padding(12.dp).fillMaxWidth(),enabled = ready) {
            Text("复测 ${flagged.size} 个待核对步骤")
        }
        LazyColumn(Modifier.weight(1f),contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (slowest != null) item {
                val timing = slowest.timing
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text("最耗时 · ${slowest.address.label(script)} · ${slowest.address.step(script).name}",
                            style=MaterialTheme.typography.titleMedium)
                        Text("${timing.phase}中位用时 ${timing.slowest} ms · 当前版本连续成功至少 3 次")
                        Text(if (timing.confirm > timing.lookup) "检查完成标志是否出现较晚，优先选择能明确证明成功的标志。"
                            else "如果按钮位置固定，可缩小识别范围。页面本身加载慢时可在设置中调整自适应等待。",
                            style=MaterialTheme.typography.bodySmall)
                        TextButton({ edit(slowest.address) },enabled=ready) { Text("检查耗时步骤") }
                    }
                }
            }
            items(rows.orEmpty(),key = { it.address }) { item ->
                val step = item.address.step(script)
                val stats = item.track
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${item.address.label(script)} · ${step.name}",style = MaterialTheme.typography.titleMedium)
                        Text(stats.percent?.let { "验证通过 ${stats.passed}/${stats.tested} · $it%" } ?: "暂无需验证的结果")
                        Text("目标超时 ${stats.targets} · 结果超时 ${stats.results} · 跳过 ${stats.absent}",
                            style = MaterialTheme.typography.bodySmall)
                        val timing = item.timing
                        if (timing.slowest > 0L) Text(listOfNotNull(
                            "查找中位用时 ${timing.lookup} ms".takeIf { timing.lookup > 0L },
                            "结果中位用时 ${timing.confirm} ms".takeIf { timing.confirm > 0L }
                        ).joinToString(" · "),style=MaterialTheme.typography.bodySmall)
                        if (timing.added > 0) Text("当前版本追加等待 ${timing.added} 次 · 其中 ${timing.passed} 次通过 · 最近追加 ${timing.latest} ms",
                            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                        if (item.stale) Text("游戏版本已变化，当前版本尚未验证。建议用虚拟屏试识别。",
                            color = MaterialTheme.colorScheme.tertiary)
                        if (item.samples > 0) Text("本机成功样本 ${item.samples} 张",style = MaterialTheme.typography.bodySmall)
                        if (item.suggestedMask) Text("已有实机验证的蒙版，可在目标编辑里套用。")
                        if (stats.unstable) Text(when {
                            stats.results > stats.targets -> "优先核对完成标志，避免重复点击。"
                            step.image.isNotBlank() -> "检查不同背景下的匹配分数，必要时添加同位置模板或定位文字。"
                            else -> "核对文字和搜索范围，再用当前画面试识别。"
                        },color = MaterialTheme.colorScheme.tertiary)
                        TextButton({ edit(item.address) },enabled = ready) { Text("检查此步") }
                    }
                }
            }
        }
    }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false },title = { Text("清除此脚本的运行统计？") },
        text = { Text("保留脚本和图标校准样本。等待策略会从下次回放重新学习。") },
        confirmButton = { TextButton(enabled = ready,onClick = {
            clearing = false
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Stability(host.store,script,0).clear() }
                    rows = emptyList()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "清除统计失败" }
            }
        }) { Text("清除") } },dismissButton = { TextButton({ clearing = false }) { Text("取消") } })
}

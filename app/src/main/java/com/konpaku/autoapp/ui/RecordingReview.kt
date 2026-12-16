package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.OfflineReview
import com.konpaku.autoapp.engine.ReviewItem
import com.konpaku.autoapp.engine.ReviewStatus
import com.konpaku.autoapp.recorder.RecordingPlan
import kotlinx.coroutines.*

private enum class ReviewFilter { ALL, ISSUES, CHANGES }

@Composable
internal fun RecordingReview(host: AutoApp, script: Script, close: () -> Unit, edit: (Int) -> Unit) {
    val rows = remember(script) { mutableStateListOf<ReviewItem>() }
    var plan by remember(script) { mutableStateOf<RecordingPlan?>(null) }
    var scan by remember(script) { mutableStateOf<Job?>(null) }
    var notice by remember(script) { mutableStateOf("") }
    var round by remember(script) { mutableIntStateOf(0) }
    var filter by remember(script) { mutableStateOf(ReviewFilter.ALL) }
    var omitted by remember(script) { mutableStateOf(emptySet<Int>()) }
    val ready = !host.active && host.busy.isBlank()
    LaunchedEffect(script, round) {
        rows.clear()
        plan = null
        notice = ""
        omitted = emptySet()
        filter = ReviewFilter.ALL
        scan = currentCoroutineContext().job
        try {
            plan = OfflineReview(script, host.store, host.vision).run { row ->
                withContext(Dispatchers.Main.immediate) { rows += row }
            }
        } catch (e: CancellationException) {
            notice = "已停止检查，未修改脚本"
            throw e
        } catch (e: Exception) {
            notice = e.message ?: "无法完成检查"
        } finally {
            scan = null
        }
    }
    val proposals = plan?.proposals.orEmpty()
    val selection = proposals.indices.filterTo(mutableSetOf()) { proposals[it].index !in omitted }
    val revision = remember(plan, omitted) {
        if (selection.isEmpty()) null else runCatching { plan?.applyTo(script, selection) }.getOrNull()
    }
    val flagged = rows.count { it.status >= ReviewStatus.INCOMPLETE }
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val list = rows.filter { row ->
        when (filter) {
            ReviewFilter.ALL -> true
            ReviewFilter.ISSUES -> row.status >= ReviewStatus.INCOMPLETE
            ReviewFilter.CHANGES -> proposals.any { it.index == row.index }
        }
    }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("集中检查", Modifier.weight(1f), style = typography.titleLarge)
            if (scan != null) TextButton(onClick = { scan?.cancel() }) { Text("停止检查") }
            else TextButton(enabled = ready, onClick = { round++ }) { Text("重新检查") }
            TextButton(onClick = close) { Text("关闭") }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${script.name} · ${rows.size} / ${script.steps.size} 步",
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = typography.titleSmall)
            if (scan != null) LinearProgressIndicator(
                progress = { rows.size.toFloat() / script.steps.size.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth())
            Text("仅在本机比对录制截图，不操作游戏。加载时长和连续画面仍需实测。",
                style = typography.bodySmall, color = colors.onSurfaceVariant)
            if (notice.isNotBlank()) Text(notice, color = colors.error, style = typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(filter == ReviewFilter.ALL, { filter = ReviewFilter.ALL }, { Text("全部") })
                FilterChip(filter == ReviewFilter.ISSUES, { filter = ReviewFilter.ISSUES }, { Text("需核对 $flagged") })
                if (proposals.isNotEmpty()) FilterChip(filter == ReviewFilter.CHANGES,
                    { filter = ReviewFilter.CHANGES }, { Text("建议 ${proposals.size}") })
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp, 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            plan?.let { result ->
                item {
                    Text("完成标志 · ${result.finish}", style = typography.bodyMedium)
                    if (result.findings.isNotEmpty()) {
                        var expand by remember(result) { mutableStateOf(false) }
                        TextButton(onClick = { expand = !expand }) {
                            Text(if (expand) "收起提示" else "查看全部录制提示 · ${result.findings.size}")
                        }
                        if (expand) result.findings.forEach { Text("• $it", style = typography.bodySmall) }
                    }
                }
            }
            if (list.isEmpty()) item {
                Text(when {
                    scan != null -> "正在比对画面…"
                    plan == null -> "可重新检查全部步骤"
                    filter == ReviewFilter.ISSUES -> "已检查的截图中没有发现待核对项"
                    else -> "暂无可检查的步骤"
                }, style = typography.bodyMedium)
            }
            items(list, key = { it.index }) { row ->
                val index = row.index
                val step = script.steps[index]
                val advice = host.assistant.adviceFor(script, index)
                val color = when (row.status) {
                    ReviewStatus.PROBLEM -> colors.error
                    ReviewStatus.INCOMPLETE -> colors.tertiary
                    ReviewStatus.MATCHED -> colors.primary
                    ReviewStatus.SKIPPED -> colors.onSurfaceVariant
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1} · ${step.name}", Modifier.weight(1f), maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = typography.titleSmall)
                            Text(row.status.label, style = typography.labelMedium, color = color)
                            TextButton(enabled = ready, onClick = {
                                scan?.cancel()
                                close()
                                edit(index)
                            }) { Text("编辑") }
                        }
                        if (row.status >= ReviewStatus.INCOMPLETE) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReviewPreview(host, script, row.before, "目标画面")
                            ReviewPreview(host, script, row.after, "结果画面")
                        }
                        Text(row.detail, style = typography.bodyMedium)
                        if (step.manual) Text("已手动编辑，将保留设置", style = typography.bodySmall)
                        if (advice.isNotEmpty()) Text("AI 提示 · $advice", style = typography.bodySmall,
                            color = colors.primary)
                        proposals.firstOrNull { it.index == index }?.let { suggestion ->
                            val checked = index !in omitted
                            Row(Modifier.fillMaxWidth().toggleable(checked) {
                                omitted = if (it) omitted - index else omitted + index
                            }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked, onCheckedChange = null)
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(suggestion.title, style = typography.titleSmall, color = colors.primary)
                                    Text(suggestion.detail, style = typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (proposals.isNotEmpty()) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(if (selection.isNotEmpty() && revision == null) "所选建议未通过校验，请调整选择"
                else "仅补充已核对的等待或完成条件，可从脚本历史撤销。", style = typography.bodySmall)
            Button(enabled = ready && revision != null, onClick = {
                revision?.let {
                    host.applyRecordingAdvice(script, it)
                    close()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("应用 ${selection.size} 项建议") }
        }
    }
}

@Composable
private fun RowScope.ReviewPreview(host: AutoApp, script: Script, file: String, title: String) {
    if (file.isBlank()) return
    val image by produceState<Bitmap?>(null, script.id, file) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(host.store.file(script, file).path,
                BitmapFactory.Options().apply { inSampleSize = 8 }) }.getOrNull()
        }
    }
    image?.let {
        Column(Modifier.weight(1f)) {
            Image(it.asImageBitmap(), title, Modifier.fillMaxWidth().height(82.dp).clip(MaterialTheme.shapes.small))
            Text(title, style = MaterialTheme.typography.labelSmall)
        }
    }
}

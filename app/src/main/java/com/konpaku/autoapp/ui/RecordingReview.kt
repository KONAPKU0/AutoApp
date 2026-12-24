package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.DeferredReview
import com.konpaku.autoapp.data.ReviewChoice
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.data.stepIndex
import com.konpaku.autoapp.data.nextMatch
import com.konpaku.autoapp.data.ReviewSource
import com.konpaku.autoapp.engine.OfflineReview
import com.konpaku.autoapp.engine.ReviewItem
import com.konpaku.autoapp.engine.ReviewStatus
import com.konpaku.autoapp.engine.interruptedStep
import com.konpaku.autoapp.engine.nextPriority
import com.konpaku.autoapp.engine.reviewPriorities
import com.konpaku.autoapp.engine.reviewTargets
import com.konpaku.autoapp.recorder.RecordingPlan
import kotlinx.coroutines.*

private enum class ReviewFilter { DEFERRED, ALL, ISSUES, CHANGES, NOTICES, PRIORITY }

@Composable
internal fun RecordingReview(host: AutoApp, script: Script, pending: List<DeferredReview>,
                             selected: Set<Int>?, close: () -> Unit, edit: (StepAddress, Boolean) -> Unit,
                             update: (Int, Step) -> Unit, opened: StepAddress?,
                             simulate: () -> Unit, append: () -> Unit) {
    val batch = selected != null
    val total = selected?.size ?: script.steps.size
    var round by remember(script.id) { mutableIntStateOf(0) }
    val cache = remember(script.id, round) { OfflineReview.Cache() }
    val rows = remember(script, round) { mutableStateListOf<ReviewItem>() }
    var plan by remember(script, round) { mutableStateOf<RecordingPlan?>(null) }
    var failure by remember(script, round) { mutableStateOf<StepAddress?>(null) }
    var scan by remember(script, round) { mutableStateOf<Job?>(null) }
    var notice by remember(script, round) { mutableStateOf("") }
    var filter by rememberSaveable(script.id) {
        mutableStateOf(when {
            batch -> ReviewFilter.ALL
            pending.isNotEmpty() -> ReviewFilter.DEFERRED
            else -> ReviewFilter.PRIORITY
        })
    }
    val deferred = filter == ReviewFilter.DEFERRED
    val priority = filter == ReviewFilter.PRIORITY
    val pendingList = rememberLazyListState()
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    fun select(next: ReviewFilter) {
        if (filter != next && next != ReviewFilter.DEFERRED) scrollScope.launch { listState.scrollToItem(0) }
        filter = next
    }
    var expanded by rememberSaveable(script.id) { mutableStateOf(false) }
    var omitted by rememberSaveable(script.id,script.steps.size) { mutableStateOf(emptySet<Int>()) }
    // Don't lay out a truncated list underneath a scrolled viewport during a recheck.
    var restoring by remember(script, round) { mutableStateOf(listState.canScrollBackward) }
    val ready = !host.active && host.busy.isBlank()
    LaunchedEffect(script, round) {
        scan = currentCoroutineContext().job
        try {
            val review = OfflineReview(script, host.store, host.vision, cache, host.assistant.options.mask)
            suspend fun report(row: ReviewItem) {
                withContext(Dispatchers.Main.immediate) { rows += row }
            }
            if (selected != null) review.testSelection(selected, ::report)
            else {
                failure = withContext(Dispatchers.IO) { script.interruptedStep(host.store) }
                plan = review.run(::report)
            }
        } catch (e: CancellationException) {
            notice = "已停止检查，未修改脚本"
            throw e
        } catch (e: Exception) {
            notice = e.message ?: "无法完成检查"
        } finally {
            scan = null
            restoring = false
        }
    }
    // Publish a stable queue only after a complete scan. A partial/cancelled check cannot
    // certify that there are no issues, or reshuffle the next button while the user taps it.
    val priorities = remember(script, plan, failure) {
        if (plan == null) emptyList() else script.reviewPriorities(rows, failure)
    }
    val proposals = plan?.proposals.orEmpty()
    val selection = proposals.indices.filterTo(mutableSetOf()) { proposals[it].index !in omitted }
    val revision = remember(script, plan, omitted) {
        if (selection.isEmpty()) null else runCatching { plan?.applyTo(script, selection) }.getOrNull()
    }
    val flagged = rows.count { it.needsReview }
    var ignored by remember(script, round) { mutableStateOf(emptySet<Int>()) }
    val notices = rows.count { it.notice != null && it.index !in ignored }
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val list = rows.filter { row ->
        when (filter) {
            ReviewFilter.DEFERRED, ReviewFilter.PRIORITY -> false
            ReviewFilter.ALL -> true
            ReviewFilter.ISSUES -> row.needsReview
            ReviewFilter.NOTICES -> row.notice != null && row.index !in ignored
            ReviewFilter.CHANGES -> proposals.any { it.index == row.index }
        }
    }
    val tree = remember(script) { script.stepIndex() }
    var cursor by rememberSaveable(script.id,filter) { mutableStateOf<StepAddress?>(null) }
    LaunchedEffect(opened) { if (opened != null) cursor = opened }
    fun inspect(address:StepAddress, compare:Boolean) {
        cursor = address
        edit(address,compare)
    }
    val targets = if (deferred) pending.mapTo(mutableSetOf()) { it.address } else list.reviewTargets()
    val lead = priorities.nextPriority(cursor)
    val next = if (priority) lead?.at else tree.nextMatch(cursor,targets)
    FullEditorDialog({ if (ready) close() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (batch) "批量试识别" else "集中检查", Modifier.weight(1f), style = typography.titleLarge)
            if (scan != null) TextButton(onClick = { scan?.cancel() }) { Text("停止检查") }
            else TextButton(enabled = ready, onClick = { round++ }) { Text("重新检查") }
            TextButton(enabled = ready, onClick = close) { Text("关闭") }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${script.name} · ${rows.size} / $total 步",
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = typography.titleSmall)
            if (scan != null) LinearProgressIndicator(
                progress = { rows.size.toFloat() / total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth())
            if (batch) Text("已匹配 ${rows.count { it.status == ReviewStatus.MATCHED }} · 需核对 $flagged · 略过 ${rows.count { it.status == ReviewStatus.SKIPPED }}",
                style = typography.labelLarge, color = colors.primary)
            Text(if (priority && plan == null) "先核对本地截图，再按影响排序。检查期间不会点击游戏。"
                else if (priority && lead != null) lead.at.label(script) + " · " + lead.reason.title + "\n" + lead.reason.nextAction()
                else if (priority) "暂无优先修复项。建议离线试跑，核对页面和分支。"
                else if (deferred && pending.isEmpty()) "待办已处理完。切到「优先修复」查看其余步骤。"
                else if (deferred) "剩余 ${pending.size} 项。点候选直接保存，不合适可进入步骤看图修改。"
                else if (batch) "按原步骤编号比对本地截图，不点击游戏、不改写规则。"
                else "体检 · 复测通过 ${rows.count { !it.needsReview && it.repeat?.reliable == true }} · 待核对 ${rows.count { it.needsReview && it.status != ReviewStatus.PROBLEM }} · 需修正 ${rows.count { it.status == ReviewStatus.PROBLEM }}",
                style = typography.bodySmall, color = colors.onSurfaceVariant)
            if (notice.isNotBlank()) Text(notice, color = colors.error, style = typography.bodySmall)
            if (!ready) Text(host.busy, style = typography.bodySmall)
            else if (host.notice.isNotBlank()) Text(host.notice, style = typography.bodySmall, color = colors.primary)
            if (!batch) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val compact = PaddingValues(horizontal=5.dp,vertical=8.dp)
                if (next != null) FilledTonalButton(enabled = ready,onClick = { inspect(next,false) },
                    modifier=Modifier.weight(1.2f),contentPadding=compact) {
                    Text(when {
                        !priority -> if (cursor == null) "开始核对" else "核对下一项"
                        cursor == null || priorities.size == 1 -> "优先处理"
                        else -> "处理下一项"
                    })
                }
                if (priority && plan != null && lead == null) Button(enabled = ready, onClick = simulate,
                    modifier=Modifier.weight(1f),contentPadding=compact) { Text("离线试跑") }
                else OutlinedButton(enabled = ready,onClick = simulate,
                    modifier=Modifier.weight(1f),contentPadding=compact) { Text("离线试跑") }
                TextButton(enabled = ready,onClick = append,
                    modifier=Modifier.weight(1f),contentPadding=compact) { Text("追加录制") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pending.isNotEmpty() || deferred) FilterChip(deferred,
                    { select(ReviewFilter.DEFERRED) }, { Text("稍后处理 ${pending.size}") })
                if (!batch) FilterChip(priority, { select(ReviewFilter.PRIORITY) },
                    { Text(if (plan == null) "优先修复" else "优先修复 ${priorities.size}") })
                FilterChip(filter == ReviewFilter.ALL, { select(ReviewFilter.ALL) }, { Text("全部") })
                if (notices > 0 || filter == ReviewFilter.NOTICES) FilterChip(filter == ReviewFilter.NOTICES,
                    { select(ReviewFilter.NOTICES) }, { Text("疑似公告 $notices") })
                FilterChip(filter == ReviewFilter.ISSUES, { select(ReviewFilter.ISSUES) }, { Text("需核对 $flagged") })
                if (proposals.isNotEmpty() || filter == ReviewFilter.CHANGES) FilterChip(filter == ReviewFilter.CHANGES,
                    { select(ReviewFilter.CHANGES) }, { Text("建议 ${proposals.size}") })
            }
        }
        if (restoring && !deferred) {
            Text("正在更新检查结果…", Modifier.weight(1f).padding(16.dp))
            return@FullEditorDialog
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = if (deferred) pendingList else listState,
            contentPadding = PaddingValues(16.dp, 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (priority) {
                val complete = plan
                if (complete == null) item {
                    Text(if (scan != null) "正在核对素材与完成条件…" else "检查尚未完成，请重新检查。")
                } else {
                    items(priorities, key = { it.at }) { item ->
                        PriorityCard(host, script, item, complete, ready, ::inspect)
                    }
                    item {
                        Text("完成标志 · ${complete.finish}", style = typography.titleSmall)
                        Text("仅有一张来源图的目标不计为复测失败。请在「全部」查看所有检查结果，离线匹配也无法验证实际点击。",
                            style = typography.bodySmall, color = colors.onSurfaceVariant)
                        if (notices > 0) TextButton(onClick = { select(ReviewFilter.NOTICES) }) {
                            Text("查看 ${notices} 条可能的公告")
                        }
                        if (proposals.isNotEmpty()) TextButton(onClick = { select(ReviewFilter.CHANGES) }) {
                            Text("查看全部 ${proposals.size} 条优化建议")
                        }
                    }
                    if (script.hasSequenceNotes()) item { SequenceNotes(script, ready) { inspect(StepAddress(it), false) } }
                }
                return@LazyColumn
            }
            if (!batch && script.hasSequenceNotes()) item {
                SequenceNotes(script, ready) { inspect(StepAddress(it), false) }
            }
            if (deferred) {
                if (pending.isEmpty()) item {
                    Text("已处理全部待办")
                    TextButton({ select(ReviewFilter.ALL) }) { Text("查看全部步骤") }
                    if (!batch && host.simpleHome && host.draftFlow == null) {
                        val nextTodo = remember(host.scripts,script.id) {
                            recordingTodos(host.scripts).firstOrNull { it.script.id != script.id }
                        }
                        if (nextTodo != null) {
                            val target = nextTodo.script
                            FilledTonalButton(enabled=ready,onClick={
                                if (!host.active && host.busy.isBlank() && target in host.scripts && host.draftFlow == null) {
                                    close()
                                    host.reviewAfterRecording=target.id
                                    host.openEditor(target)
                                }
                            }) { Text("下一份待办 · " + target.game.name + " · " + target.name) }
                        }
                    }
                }
                items(pending, key = { it.path }) { entry ->
                    DeferredCard(host, script, entry, ready, ::inspect) { choice ->
                        runCatching {
                            val image = choice?.image.orEmpty()
                            require(image.isEmpty() || host.store.file(script, image).length() > 0L) {
                                "原模板已缺失，请编辑此步重新选图"
                            }
                            val resolved = entry.resolve(choice)
                            cursor = entry.address
                            update(entry.index, resolved)
                        }.onFailure { notice = it.message ?: "无法应用录制建议" }
                    }
                }
                return@LazyColumn
            }
            plan?.let { result ->
                item {
                    Text("完成标志 · ${result.finish}", style = typography.bodyMedium)
                    Text("只读检查 · 通过率只统计额外同页截图，不含模板来源图。加载与实际点击仍需实测。", style = typography.bodySmall)
                    if (result.findings.isNotEmpty()) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起提示" else "查看全部录制提示 · ${result.findings.size}")
                        }
                        if (expanded) result.findings.forEach { Text("• $it", style = typography.bodySmall) }
                    }
                }
            }
            if (list.isEmpty()) item {
                Text(when {
                    scan != null -> "正在比对画面…"
                    batch && rows.size < total -> "可重新检查所选步骤"
                    !batch && plan == null -> "可重新检查全部步骤"
                    filter == ReviewFilter.ISSUES -> "已检查的截图中没有发现待核对项"
                    filter == ReviewFilter.CHANGES -> "没有可应用的建议"
                    filter == ReviewFilter.NOTICES -> "没有待确认的公告"
                    else -> "暂无可检查的步骤"
                }, style = typography.bodyMedium)
            }
            items(list, key = { it.index }) { row ->
                val index = row.index
                val step = script.steps[index]
                val advice = remember(step) { host.assistant.adviceFor(step) }
                val color = when (row.status) {
                    ReviewStatus.PROBLEM -> colors.error
                    ReviewStatus.INCOMPLETE -> colors.tertiary
                    ReviewStatus.MATCHED -> if (row.needsReview) colors.tertiary else colors.primary
                    ReviewStatus.SKIPPED -> colors.onSurfaceVariant
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1} · ${step.name}", Modifier.weight(1f), maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = typography.titleSmall)
                            Text(if (row.status == ReviewStatus.MATCHED && row.needsReview) "待复核" else row.status.label,
                                style = typography.labelMedium, color = color)
                            TextButton(enabled = ready, onClick = { inspect(StepAddress(index), false) }) { Text("编辑") }
                        }
                        if (pending.any { it.index == index }) Text("有稍后处理的提示", color = colors.tertiary)
                        if (row.status >= ReviewStatus.INCOMPLETE || row.notice != null && index !in ignored)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReviewPreview(host, script, row.before, "目标画面")
                            ReviewPreview(host, script, row.after, "结果画面")
                        }
                        Text(row.detail, style = typography.bodyMedium)
                        if (index !in ignored) row.notice?.let { sample ->
                            NoticeChoice(sample,ready && scan == null, { ignored = ignored + index }) { global ->
                                host.acceptNotice(script,index,sample,global) { round++ }
                            }
                        }
                        row.repeat?.let { Text(it.text, style = typography.bodySmall, color = color) }
                        if (step.manual) Text("已手动编辑，将保留设置", style = typography.bodySmall)
                        if (advice.isNotEmpty()) Text("AI 提示 · $advice", style = typography.bodySmall,
                            color = colors.primary)
                        if (step.kind.canReidentify) {
                            TextButton(enabled = ready, onClick = { inspect(StepAddress(index), true) }) { Text("重新识别此步") }
                        } else if (step.yes.isNotEmpty() || step.no.isNotEmpty()) {
                            ChildSteps(host, script, StepAddress(index), ready, row, ::inspect)
                        }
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
        if (!deferred && !priority && proposals.isNotEmpty()) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (revision != null && revision.steps.count { it.lostJump } > script.steps.count { it.lostJump })
                Text("跳转目标将失效，相关超时会改为暂停。", color = colors.error, style = typography.bodySmall)
            Text(if (selection.isNotEmpty() && revision == null) "所选建议未通过校验，请调整选择"
                else "只应用已勾选的蒙版、等待或完成条件，可从脚本历史撤销。", style = typography.bodySmall)
            Button(enabled = ready && revision != null, onClick = {
                revision?.let {
                    host.applyRecordingAdvice(script, it)
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("一键优化 · 应用 ${selection.size} 项建议") }
        }
    }
}

@Composable
private fun DeferredCard(host: AutoApp, script: Script, entry: DeferredReview, ready: Boolean,
                         edit: (StepAddress, Boolean) -> Unit, resolve: (ReviewChoice?) -> Unit) {
    val step = entry.step
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${entry.path} · ${step.name}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton({ edit(entry.address, false) }, enabled = ready) { Text("编辑") }
            }
            if (entry.hint.source != ReviewSource.MANUAL) Text(entry.hint.source.label,
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
            Text(entry.hint.detail, style = MaterialTheme.typography.bodyMedium)
            val advice = remember(step) { host.assistant.adviceFor(step) }
            if (advice.isNotBlank()) Text("AI 提示 · $advice", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReviewPreview(host, script, step.before, "目标画面")
                ReviewPreview(host, script, step.after, "结果画面")
            }
            Text("当前目标 · " + step.text.ifBlank { step.kind.caption() }, style = MaterialTheme.typography.bodySmall)
            entry.hint.choices.forEach { choice ->
                FilledTonalButton({ resolve(choice) }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                    Text(if (choice.text.isNotEmpty() && choice.text !in choice.caption)
                        "${choice.caption} · ${choice.text}" else choice.caption)
                }
            }
            OutlinedButton({ resolve(null) }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                Text(if (entry.hint.choices.isEmpty()) "确认已检查" else "保留当前目标")
            }
            if (step.kind.canReidentify)
                TextButton({ edit(entry.address, true) }, enabled = ready) { Text("重新识别此步") }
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

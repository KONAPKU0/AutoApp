package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.recorder.resultFrames
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Only change the offline reference. Never change an inherited marker or a click policy. */
internal fun Step.withReference(path:String?) = if (path == null) this else copy(
    after = path, frames = (frames + after).filter { it.isNotBlank() && it != path }.distinct().takeLast(4)
)

private data class Example(val source:SampleSource, val before:Boolean=false, val incident:Boolean=false)
private data class EditTool(val tool:FrameTool, val result:Boolean, val source:SampleSource)

private fun samples(
    store: Store, full: Script, at: StepAddress, siblings:Script, index:Int, marker:Outcome?, capture:SampleSource?,
):List<Example> = buildList {
    val step=siblings.steps[index]
    if (step.before.isNotBlank()) add(Example(SampleSource("录制前",step.before),true))
    if (capture != null) add(Example(capture))
    val recorded = resultFrames(siblings,index).filter { it.first != step.before }
    recorded.firstOrNull()?.let { add(Example(SampleSource(it.second,it.first))) }
    store.replayEvidence.history(full,at,marker)?.let { pair ->
        add(Example(SampleSource("实跑目标",bytes=pair.target),true))
        pair.result?.let { add(Example(SampleSource("实跑结果",bytes=it))) }
    }
    store.incidentFor(full,at)?.let { add(Example(SampleSource("异常现场",it),incident=true)) }
    if (full.sampleSlot.isEmpty()) store.replayEvidence.otherContext(full,at)?.let { pair ->
        add(Example(SampleSource("其他位置或参数 · 目标",bytes=pair.target),true))
        pair.result?.let { add(Example(SampleSource("其他位置或参数 · 结果",bytes=it))) }
    }
    recorded.drop(1).forEach { (file,title) -> add(Example(SampleSource(title,file))) }
}

/** Compare without running the game or dispatching an action. Failure frames are for inspection,
 * never automatic positive examples. All edits stay in the existing step draft until Save. */
@Composable
internal fun SampleComparison(
    host:AutoApp, full:Script, at:StepAddress, script:Script, index:Int, marker:Outcome?,
    draft:Step, target:RecognitionRule, result:RecognitionRule, more:List<RecognitionRule>,
    capture:SampleSource?, initiallyOpen:Boolean, reference:(SampleSource)->Unit, editTarget:(RecognitionRule)->Unit,
    editResult:(RecognitionRule)->Unit,
) {
    var open by remember { mutableStateOf(initiallyOpen) }
    OutlinedButton({ open=true },modifier=Modifier.fillMaxWidth()) { Text("对照录制、实跑与失败画面") }
    if (capture!=null) Text("已换结果参考图，保存后生效。",style=MaterialTheme.typography.bodySmall)
    if (!open) return
    val scope = rememberCoroutineScope()
    val tap = draft.kind.isTap()
    val positions = remember(full,host.flows) {
        buildList {
            add("原脚本" to full)
            host.flows.forEach { flow ->
                flow.parts.forEachIndexed { n, part ->
                    if (part.scriptId == full.id)
                        runCatching { part.bind(full) }.getOrNull()?.let {
                            val args=part.arguments.values.joinToString(" / ").ifBlank { "默认" }
                            add("${flow.name} · 第 ${n+1} 项 · $args" to it)
                        }
                }
            }
        }
    }
    var slot by remember { mutableIntStateOf(0) }
    val context = positions.getOrNull(slot)?.second ?: full
    val examples by produceState<List<Example>?>(null,context,context.sampleSlot,capture) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { samples(host.store,context,at,script,index,marker,capture) }.getOrDefault(emptyList())
        }
    }
    val rows = examples.orEmpty()
    var selected by remember(examples) { mutableIntStateOf(0) }
    val sample = rows.getOrNull(selected)
    val drafts=remember(target,result,more) {
        (more + target + result).flatMap { it.draftImages.entries }.associate { it.key to it.value }
    }
    var report by remember(examples,draft) { mutableStateOf(listOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember(sample) { mutableStateOf("") }
    var notice by remember(sample) { mutableStateOf("") }
    var operation by remember { mutableStateOf<EditTool?>(null) }
    fun checkAll() {
        if (busy) return
        busy=true
        report=emptyList()
        scope.launch {
            try {
                val checks=mutableListOf<String>()
                for (example in rows) {
                    ensureActive()
                    val line = try {
                        val frame=example.source.load(host,script)
                        try {
                            val found=if(target.mode==MatchMode.ORIGINAL) null else
                                inspectFrame(host,script,draft,frame,false,drafts)
                            val finish=if (draft.outcome==null || !draft.verifyResult) null else
                                inspectFrame(host,script,draft,frame,true,drafts,found?.labels?.ifEmpty { null })
                            buildString {
                                append(example.source.title)
                                if (found==null && finish==null) append(" · 无识别条件")
                                if (found!=null) append(if(found.success) " · 目标命中" else " · 目标未命中")
                                if (finish!=null) append(when {
                                    !finish.success -> " · 结果未命中"
                                    example.before -> " · 点击前已满足结果，请更换条件"
                                    example.incident -> " · 异常画面也满足结果，请核对是否误认"
                                    else -> " · 结果命中"
                                })
                                if (found?.success == true && finish?.success == true) append(" · 两者重叠")
                            }
                        } finally { frame.recycle() }
                    } catch (e:CancellationException) { throw e }
                    catch (_:Exception) { example.source.title+" · 无可用画面" }
                    checks += line
                    report=checks.toList()
                }
            } finally { busy=false }
        }
    }
    FullEditorDialog(close={open=false}) {
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton({open=false}) { Text("返回") }
            Text("画面对照",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Button({checkAll()},enabled=!busy && rows.isNotEmpty()) { Text("全部试识别") }
        }
        if (positions.size>1) Row(Modifier.horizontalScroll(rememberScrollState())) {
            positions.forEachIndexed { n, pair ->
                FilterChip(slot==n,{slot=n},label={ Text(pair.first) },enabled=!busy)
            }
        }
        if (examples==null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (rows.isEmpty()) {
            if (examples!=null) Text("暂无可用画面。可在设置中开启「成功回放留样」，或从编辑器补拍。",Modifier.padding(16.dp))
            return@FullEditorDialog
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            rows.forEachIndexed { i,item ->
                FilterChip(i==selected,{selected=i},label={Text(item.source.title)},enabled=!busy)
            }
        }
        if (sample!=null) {
            var bitmap by remember(sample) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(sample) {
                try { bitmap=sample.source.load(host,script) }
                catch(e:CancellationException) { throw e }
                catch(e:Exception) { error=e.message ?: "该图不可用" }
            }
            val frame=bitmap
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
                if (frame!=null) FrameSurface(frame,FrameTool.TEST,emptyList(),target.imageBox ?: target.textBox,
                    target.x.takeIf { tap },target.y.takeIf { tap },{},{},{ _,_-> })
                else if (error.isBlank()) CircularProgressIndicator()
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text("以下对照按编辑草稿试算，不会点击。历史图和失败图不计为当前规则已通过。",style=MaterialTheme.typography.bodySmall)
                if (slot!=0) Text("流程位置仅切换实跑样本。请核对当前草稿目标。",style=MaterialTheme.typography.bodySmall)
                if (rows.none { it.source.bytes != null && it.source != capture })
                    Text("当前步骤暂无实跑留样。",style=MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
                if (notice.isNotBlank()) Text(notice,color=MaterialTheme.colorScheme.primary)
                var correct by remember(sample) { mutableStateOf(false) }
                if (sample.incident && tap) Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(correct,{correct=it})
                    Text("我已确认这张异常截图实际是正确结果页",style=MaterialTheme.typography.bodySmall)
                }
                if (tap && !sample.before) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(enabled=!busy && frame!=null && sample.source!=capture && (!sample.incident || correct),onClick={
                        if(frame!=null) {
                            busy=true
                            scope.launch {
                                try {
                                    val data=withContext(Dispatchers.IO) {
                                        val out=ByteArrayOutputStream()
                                        check(frame.compress(Bitmap.CompressFormat.PNG,100,out))
                                        out.toByteArray()
                                    }
                                    reference(SampleSource("新参考图","frame-${UUID.randomUUID()}.png",bytes=data))
                                    open=false
                                } catch(e:CancellationException) { throw e }
                                catch(_:Exception) { error="参考图保存失败" }
                                finally { busy=false }
                            }
                        }
                    }) { Text("只换结果参考图") }
                    TextButton({operation=EditTool(FrameTool.SUGGEST,true,sample.source)},enabled=!busy && frame!=null) {
                        Text("重新选完成标志")
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton({operation=EditTool(FrameTool.TEMPLATE,false,sample.source)},enabled=!busy && frame!=null) {
                        Text("重新选目标")
                    }
                    if (target.mode==MatchMode.IMAGE && target.imageBox!=null && target.image.isNotBlank()) {
                        TextButton({operation=EditTool(FrameTool.EXTRA,false,sample.source)},
                            enabled=!busy && frame!=null && target.group?.extra.orEmpty().size<3) { Text("保留原图并追加外观") }
                        TextButton({operation=EditTool(FrameTool.REJECT,false,sample.source)},
                            enabled=!busy && frame!=null && target.group?.negative.orEmpty().size<3) { Text("记为错误外观") }
                    }
                }
                if (tap) Text("设置参考图会把该图保存为脚本素材，随脚本备份。修改完成标志会影响回放。",style=MaterialTheme.typography.bodySmall)
                report.forEach { Text(it,style=MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    operation?.let { op ->
        FrameWorkbench(host,script,index,draft,if(op.result) result else target,op.result,
            op.tool,op.source,{},capture,null,{operation=null}) {
            if(op.result) editResult(it) else editTarget(it)
            operation=null
            report=emptyList()
            if(op.tool==FrameTool.EXTRA || op.tool==FrameTool.REJECT) {
                notice="已加入草稿，请全部试识别。返回编辑器保存后生效。"
            } else open=false
        }
    }
}

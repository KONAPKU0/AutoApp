package com.konpaku.autoapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.recorder.resultFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CompletionDialog(host: AutoApp, script: Script, index: Int, dismiss: () -> Unit) {
    val step = script.steps.getOrNull(index) ?: return
    val saved = step.completionGuard
    val recordings = remember(script,index) {
        resultFrames(script,index).map { (file,title) -> SampleSource(title,file) }
    }
    var source by remember(script,index) { mutableStateOf(recordings.firstOrNull()) }
    var generation by remember { mutableIntStateOf(0) }
    var evidence by remember(script,index) { mutableStateOf(saved) }
    var count by remember(script,index) { mutableIntStateOf(1) }
    var message by remember { mutableStateOf("请选择完成后的任务页") }
    fun choose(value:SampleSource) {
        evidence=null
        count=1
        source=value
        generation++
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri!=null) choose(SampleSource("本机截图",uri=uri))
    }
    LaunchedEffect(script,index,generation) {
        if (saved!=null) return@LaunchedEffect
        val sample = source ?: return@LaunchedEffect
        message="正在本机核对操作前画面和「${sample.title}」…"
        suspend fun words(frame:SampleSource): List<StatusWord> = withContext(Dispatchers.Default) {
            val bitmap = frame.load(host,script)
            try { host.vision.read(bitmap).statusWords() } finally { bitmap.recycle() }
        }
        try {
            val before = words(SampleSource("操作前",step.before))
            val after = words(sample)
            evidence = withContext(Dispatchers.Default) { step.suggestCompletion(before,after) }
        } catch (cancel:CancellationException) { throw cancel }
        catch (e:Exception) { message=e.localizedMessage ?: "无法识别两种状态，请重新选择" }
    }
    val proof=evidence
    val revised = remember(proof,count,script,index) {
        runCatching {
            if (saved!=null) script.insertSteps(index,1,step.yes).also { checkScript(it,1,null) }
            else if (proof!=null) script.withCompletion(index,count,proof)
            else null
        }
    }
    AlertDialog(onDismissRequest=dismiss,title={ Text("已完成时跳过") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if (saved==null) {
                Text("请选择同一任务完成后的画面。只保存状态文字、位置和页面标志。")
                recordings.forEach { frame ->
                    TextButton(onClick={ choose(frame) }) { Text(frame.title) }
                }
                Row {
                    TextButton(onClick={ choose(SampleSource("虚拟屏")) }) { Text("补拍虚拟屏") }
                    TextButton(onClick={ picker.launch("image/*") }) { Text("导入截图") }
                }
                if (proof==null) Text(message) else Text("已核对 · ${source?.title}")
            }
            if (proof!=null) {
                Text("操作「${proof.action.text}」  →  完成「${proof.done.text}」")
                Text("页面标志 · "+proof.anchors.joinToString("、") { it.text })
                if (saved==null && proof.wholeTask()) {
                    Text("仅选择同一任务的连续步骤。请保留后续导航和其他任务。")
                    RangeCount("从第 ${index+1} 步起",count,1,minOf(32,script.steps.size-index)) { count=it }
                } else if (!proof.wholeTask()) Text("单行状态只跳过当前项，请确认同一行的任务名。")
                val actions = if (saved==null) script.steps.subList(index,index+count) else step.yes
                Text("跳过范围 · "+actions.joinToString(" → ") { it.name })
                Text("连续两帧确认页面标志和完成状态才跳过。证据不足或冲突时等待，超时暂停。")
            }
            revised.exceptionOrNull()?.let { Text(it.message ?: "请调整范围",color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={
        TextButton(enabled=revised.getOrNull()!=null,onClick={
            val update=revised.getOrNull() ?: return@TextButton
            host.applyRecordingAdvice(script,update)
            dismiss()
        }) { Text(if (saved==null) "确认保存" else "移除判断并保留步骤") }
    },dismissButton={ TextButton(onClick=dismiss) { Text("取消") } })
}

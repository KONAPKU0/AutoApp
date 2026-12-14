package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.Inspection
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ScriptHealth(host: AutoApp, script: Script, ready: Boolean, select: (Int)->Unit) {
    val result by produceState<ScriptAudit?>(null,script) {
        value = withContext(Dispatchers.IO) {
            script.audit { name -> runCatching { host.store.file(script,name).length()>0 }.getOrDefault(false) }
        }
    }
    val audit = result ?: return
    var open by remember(script) { mutableStateOf(false) }
    OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={open=true}) {
        Text("脚本体检  ·  ${audit.score} 分  ·  ${audit.issues.size} 项提醒")
    }
    if (open) AlertDialog(onDismissRequest={open=false},title={Text("脚本体检")},
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        text={ Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("共 ${audit.taps} 个点击，${audit.checked} 个设有结果验证。评分只检查配置，不代表实测成功率。")
            if (audit.issues.isEmpty()) Text("未发现配置问题，首次运行请观察一轮。")
            audit.issues.forEach { issue ->
                TextButton(enabled=ready && issue.index>=0, onClick={open=false;select(issue.index)}) {
                    Text((if(issue.index>=0) "第 ${issue.index+1} 步  " else "")+issue.reason,
                        color=if(issue.blocking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
            if(audit.variants.isNotEmpty()) Text("已学习的备用状态 · 移除后可撤销")
            audit.variants.forEach { (name,i) ->
                val image by produceState<android.graphics.Bitmap?>(null,name) {
                    value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(host.store.file(script,name).path) }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    image?.let { Image(it.asImageBitmap(),"备用状态",Modifier.size(68.dp,40.dp)) }
                    Text("第 ${i+1} 步",Modifier.weight(1f).padding(6.dp))
                    TextButton(enabled=ready,onClick={open=false;host.saveEdit(script.withoutState(name))}) { Text("移除") }
                }
            }
        }}, confirmButton={TextButton(onClick={open=false}){Text("关闭")}})
}

@Composable
internal fun PausedFailure(host:AutoApp,script:Script,close:()->Unit) {
    val record = remember(script,host.player?.failureImage) { Reports.latest(host.store,script) }
    if (record == null || record.failureImage != host.player?.failureImage || record.reason != host.player?.lastFailure) {
        LaunchedEffect(Unit) { close() }
    } else FailureDetails(host,record,script,close)
}

@Composable
internal fun LearnVariant(host:AutoApp,script:Script,record:TaskRecord,entry:Inspection,close:()->Unit) {
    val d = entry.diagnosis
    val step = d.step ?: return
    if (entry.stale || entry.failure==null || d.sensitive || d.loading || d.popup || d.disconnected ||
        !d.timeout || !record.reason.startsWith(step.name+" · ") || record.failureImage=="failure.jpg") return
    val live = host.active
    val result = step.verifyResult && step.resultMarker(script.steps.getOrNull(record.step)) != null &&
        record.reason.contains("等待点击结果超时")
    if (!step.acceptsVariant() && !result) return
    if (live && (result || !host.paused || host.player?.failureImage != record.failureImage ||
            host.inProgress != script || host.player?.lastFailure != record.reason)) return
    val name = Reports.image(host.store,script,record)
    if (name.isBlank()) return
    var edit by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Replacement?>(null) }
    val label = if (step.kind == Kind.IF) "第二分支（跳过或仅核对）" else "预期结果"
    OutlinedButton(onClick={edit=true},enabled=host.busy.isBlank()) { Text("学习另一种已完成画面") }
    if (edit) ImageDetail(host, script, step, name, result=true, frame=true, close={edit=false},learning=true) {
        edit=false; pending=it
    }
    pending?.let { crop ->
        AlertDialog(onDismissRequest={pending=null},title={Text("确认这个标志代表已完成？")},
            properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
            text={ Column {
                val image = remember(crop) { BitmapFactory.decodeByteArray(crop.bytes,0,crop.bytes.size) }
                Image(image.asImageBitmap(),"所选标志",Modifier.fillMaxWidth().heightIn(max=106.dp))
                Text("第 ${record.step} 步将用这一局部画面补充$label。请核对它只在已完成时出现。保留原图，不增加点击。")
                if (live) Text("保存后立即重新识别当前页面，匹配后继续执行。")
            }},confirmButton={TextButton(onClick={ close();host.saveVariant(script,record,crop,live) }) {
                Text(if(live) "保存并继续" else "保存备用状态") }},
            dismissButton={TextButton(onClick={pending=null}){Text("取消")}})
    }
}

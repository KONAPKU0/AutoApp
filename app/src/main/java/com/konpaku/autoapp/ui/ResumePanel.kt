package com.konpaku.autoapp.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.Inspection
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.*

private fun AutoApp.canFollow(script: Script, record: TaskRecord): Boolean {
    val target = player ?: return false
    return paused && script === inProgress && target.failureImage == record.failureImage &&
        target.lastFailure == record.reason && target.pausedPoint?.index == record.step-1
}

private fun AutoApp.archivePoints(script: Script, record: TaskRecord) =
    script.restartPoints(record,ledger.snapshot.value,flows.singleOrNull { it.id==record.planId },ledger.dateFor(script.game))

private suspend fun AutoApp.resumeChecked(script:Script, record:TaskRecord, point:ResumePoint, live:Boolean, target:Player?) {
    val display = displayId
    val remote = checkNotNull(link.device) { "设备已断开" }
    fun current() {
        val matches = if(live) player===target && target?.pausedPoint===point && canFollow(script,record)
            else !active && point in archivePoints(script,record)
        check(matches && display>0 && display==displayId && game==script.game && link.device===remote) {
            "游戏、脚本或断点已变化"
        }
    }
    current()
    val persisted=if(live) checkpointSource(script) else script
    check(busy.isBlank())
    busy="正在核对两次实时画面"
    try {
        cancelTouch()
        withContext(Dispatchers.IO) {
            check(store.scripts().singleOrNull { it.id==script.id } == persisted &&
                store.file(script,"script.json").lastModified() <= record.startedAt) { "脚本已修改，请重新检查" }
            point.verifyLive(script,remote,store,vision)
        }
        current()
        if(!live) withContext(Dispatchers.IO) { store.claimResume(script,record) }
    } finally { busy="" }
    current()
    if(live) {
        checkNotNull(target).confirmPoint(point)
        togglePause()
    } else resumeVerified(script,point.index,display)
}

@Composable
internal fun ResumePanel(host:AutoApp,script:Script,record:TaskRecord,entry:Inspection,close:()->Unit) {
    if (entry.stale || entry.diagnosis.sensitive || record.step <= 0) return
    val live = host.active
    val player = host.player
    val points = if (live) {
        if (!host.canFollow(script,record)) return
        listOfNotNull(player?.pausedPoint)
    } else host.archivePoints(script,record)
    if (points.isEmpty()) {
        if (record.state==TaskState.REVIEW) Text("没有可安全接续的只读标志，请先人工核实结果。",
            style=MaterialTheme.typography.bodySmall)
        return
    }
    var selected by remember { mutableStateOf<ResumePoint?>(null) }
    var message by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    Text("断点恢复",style=MaterialTheme.typography.titleMedium)
    Text(if (live) "先在预览里手动处理弹窗，再回到这里核对当前画面。通过后保留本轮和队列位置。"
        else "先在游戏中回到对应页面，收起预览再打开此记录。每处断点仅可使用一次。只续跑此脚本剩余部分，托管结果仍需人工核实。",
        style=MaterialTheme.typography.bodySmall)
    if (host.game != script.game) {
        if (!live && host.game == null)
            OutlinedButton(onClick={close();host.open(script.game)},enabled=host.busy.isBlank()) { Text("只打开游戏预览") }
        else Text("请先切换到本脚本的游戏和分辨率")
        return
    }
    points.forEach { point ->
        OutlinedButton(onClick={selected=point},enabled=host.busy.isBlank()) {
            Text("第 ${point.index+1} 步 · ${point.mode.title}")
        }
    }
    if (message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.error)
    selected?.let { point ->
        AlertDialog(onDismissRequest={selected=null},properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
            title={ Text("核对第 ${point.index+1} 步后续跑？") },
            text={ Text("「${script.steps[point.index].name}」\n${point.mode.title}。连续两次匹配当前虚拟屏的标志后将继续执行，后续录制动作会实际生效。请确认游戏内的领取和消耗情况。") },
            dismissButton={ TextButton(onClick={selected=null}) { Text("取消") } },
            confirmButton={ TextButton(enabled=host.busy.isBlank(), onClick={
                selected=null
                message=""
                scope.launch {
                    try {
                        host.resumeChecked(script,record,point,live,player)
                        close()
                    } catch (cancel:CancellationException) { throw cancel }
                    catch (error: IllegalStateException) { message=error.message?.take(96) ?: "核对失败" }
                    catch (_: Exception) { message="无法核对当前画面，请检查连接和本地素材" }
                }
            }) { Text("已核实，匹配后继续") } })
    }
}

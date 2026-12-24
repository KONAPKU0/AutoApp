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
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.*

@Composable
internal fun NavigationEditor(host:AutoApp,script:Script,close:()->Unit) {
    val scope=rememberCoroutineScope()
    val store=host.store
    val sources=host.scripts.filter { candidate ->
        !candidate.shared && candidate.game.compatibleWith(script.game) && candidate.steps.any { it.permitsNavigation() }
    }
    var cfg by remember(script) { mutableStateOf<GameAssist?>(null) }
    var revision by remember(script) { mutableStateOf("") }
    var selected by remember(script) { mutableStateOf<List<NavEdge>>(emptyList()) }
    var checked by remember(script) { mutableStateOf<List<NavEdge>>(emptyList()) }
    var sourceId by remember(script) { mutableStateOf(sources.firstOrNull { it.id==script.id }?.id
        ?: sources.firstOrNull()?.id.orEmpty()) }
    var message by remember(script) { mutableStateOf("") }
    var status by remember(script) { mutableStateOf("读取页面…") }
    var busy by remember(script) { mutableStateOf(true) }
    val source=sources.singleOrNull { it.id==sourceId }
    val ready=!host.active && host.busy.isBlank() && !busy
    LaunchedEffect(script) {
        try {
            val profile=withContext(Dispatchers.IO) { store.assist(script.game) }
            cfg=profile
            val existing=withContext(Dispatchers.IO) {
                val permit=store.navigationPermit(script)
                if (permit!=null) store.boundNavigation(script,permit,profile)
                permit
            }
            selected=existing?.edges.orEmpty()
            status=if (existing==null) "未启用" else "本机已批准 ${selected.size} 项"
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) { status="已有路径失效，需重新核对" }
        try {
            cfg?.let { profile -> revision=withContext(Dispatchers.IO) { store.navRevision(script,profile.pages) } }
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) { message="页面素材丢失，请在页面库重新记录" }
        finally { busy=false }
    }
    val pagesReady=(cfg?.pages?.size ?: 0)>=2 && revision.isNotBlank()
    val policyReady=script.recovery.mode==FailureMode.PAUSE && script.steps.any { it.navigationGoal() }
    fun save(permit:NavigationPermit?) {
        if (!ready) return
        busy=true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.approveNavigation(script,permit) }
                host.notice=if (permit==null) "已停用页面找回" else "已批准 ${permit.edges.size} 项导航 · 仅限本机"
                close()
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) { message=e.message ?: "保存失败" }
            finally { busy=false }
        }
    }
    FullEditorDialog(close) {
        Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("按已录路径找回页面",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            TextButton(onClick=close) { Text("关闭") }
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item {
                Text(status,style=MaterialTheme.typography.titleMedium)
                Text("本脚本查找顶层等待或导航文字超时后，若目标还没点击，按批准的路径回到录制页再查找。每次执行本段最多尝试一次、最多三次导航。每跳核对两帧，不重跑其他步骤。",
                    style=MaterialTheme.typography.bodySmall)
                if (!pagesReady) Text("先在游戏预览的页面库记录至少两个不同页面。",color=MaterialTheme.colorScheme.error)
                if (!policyReady) Text("需将脚本异常处理设为「暂停」，目标步骤有操作前画面且超时处理遵循脚本。",color=MaterialTheme.colorScheme.error)
                Text("仅支持任务、主页、邮件、活动等有明确文字的入口。选择同游戏脚本，用录制前后画面核对路径。修改页面标志或步骤后请重新批准。",style=MaterialTheme.typography.bodySmall)
            }
            if (sources.isEmpty()) item {
                Text("没有可用的导航录制。请录制进入任务等页面的文字点击，保留前后画面，开启结果检查和未响应时重试。")
            }
            if (sources.isNotEmpty() && !busy) item {
                ScriptPicker("导航来源",sources,sourceId) { sourceId=it;checked=emptyList();message="" }
                OutlinedButton(enabled=ready && pagesReady && source!=null,onClick={
                    val demo=source ?: return@OutlinedButton
                    val profile=cfg ?: return@OutlinedButton
                    busy=true
                    checked=emptyList()
                    scope.launch {
                        val found=mutableListOf<NavEdge>()
                        try {
                            val inspector=NavigationVision(script,store,host.vision,profile)
                            val candidates=demo.steps.indices.filter { demo.steps[it].permitsNavigation() }
                            for ((n,index) in candidates.withIndex()) {
                                ensureActive()
                                if (host.active || host.busy.isNotBlank()) { message="已停止检查"; return@launch }
                                message="离线核对 ${n+1}/${candidates.size}"
                                val edge=withContext(Dispatchers.Default) {
                                    runCatching { inspector.propose(demo,index) }.getOrNull()
                                }
                                if(edge!=null) found+=edge
                            }
                            checked=found.toList()
                            message="通过 ${found.size}/${candidates.size} 项。两页不同、标志唯一且文字与原触点一致才可选。"
                        } finally { busy=false }
                    }
                }) { Text("用录制画面检查路径") }
            }
            if (message.isNotBlank()) item { Text(message,style=MaterialTheme.typography.bodyMedium) }
            item { Text("允许找回时点击 · 已选 ${selected.size}/12",style=MaterialTheme.typography.titleMedium) }
            items((selected+checked).distinct()) { edge ->
                val demo=sources.singleOrNull { it.id==edge.source }
                val action=demo?.steps?.getOrNull(edge.index)
                val enabled=edge in selected
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(enabled,{ choose ->
                            if (choose) selected=selected+edge
                            else { selected=selected-edge; checked=(checked+edge).distinct() }
                        },enabled=ready && (enabled || selected.size<12))
                        Column(Modifier.weight(1f)) {
                            Text(edge.from+" → "+edge.to,style=MaterialTheme.typography.titleSmall)
                            Text("${demo?.name.orEmpty()} · 第 ${edge.index+1} 步「${action?.text.orEmpty()}」",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            item { Text("遇到多条同长路径、陌生弹窗、页面不确定或前一操作未核实会暂停。批准仅对本脚本生效，不随导出转移。",
                style=MaterialTheme.typography.bodySmall) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton({save(null)},enabled=ready) { Text("停用并清空") }
            Button({ save(NavigationPermit(revision,selected)) },enabled=ready && policyReady && pagesReady && selected.isNotEmpty()) {
                Text("批准并启用")
            }
        }
    }
}

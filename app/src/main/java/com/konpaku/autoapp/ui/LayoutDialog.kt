package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.scanLayout
import com.konpaku.autoapp.installedVersion
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Composable
internal fun LayoutDialog(host:AutoApp,game:Game,close:()->Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var plan by remember(refresh) { mutableStateOf<LayoutRefresh?>(null) }
    var last by remember { mutableStateOf(emptyList<PublishedTarget>()) }
    var selected by remember(refresh) { mutableStateOf(emptySet<Int>()) }
    var status by remember(refresh) { mutableStateOf("正在核对虚拟屏的两帧画面…") }
    var failed by remember(refresh) { mutableStateOf(false) }
    var undo by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val ready=host.game==game && !host.active && host.player==null && host.busy.isBlank() && host.displayId>0
    LaunchedEffect(refresh) {
        try {
            check(ready) { "请先停止录制或回放" }
            last=withContext(Dispatchers.IO) { host.store.previousPublication(profileAssets(game),true) }
            val remote=checkNotNull(host.link.device) { "请先进入游戏" }
            val version=host.installedVersion(game.pkg)
            plan=host.store.scanLayout(game,version,remote,host.vision) { done,total ->
                withContext(Dispatchers.Main.immediate) { status="已检查 $done / $total 处" }
            }
        } catch (e:CancellationException) { throw e }
        catch (e:Exception) { failed=true; status=e.message?.take(128) ?: "无法完成检测" }
    }
    FullEditorDialog(close) {
        Column(Modifier.fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("改版适配",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                if (last.isNotEmpty()) TextButton(enabled=ready,onClick={undo=true;confirm=true}) { Text("撤销上次适配") }
                if (plan!=null || failed) TextButton(enabled=ready,onClick={refresh++}) { Text("重新检测") }
                TextButton(close) { Text("关闭") }
            }
            val scan=plan
            if (scan==null) {
                Text(status)
                if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Text("版本号 ${scan.version} · 检查 ${scan.checked} 处 · 原位置规则仍命中 ${scan.unchanged} 处 · 可适配 ${scan.changes.size} 处",
                    style=MaterialTheme.typography.bodyMedium)
                Text("只调整普通按钮的识别范围。需在原录制页和当前两帧均有唯一目标，另有两个页面标志。其他页面请切换后再检测。",style=MaterialTheme.typography.bodySmall)
                if (scan.changes.isEmpty()) Text("此页没有可确认的位移。未命中或证据不足的步骤保持原样，不会标记为成功。")
                LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(scan.changes) { i,change ->
                        val script=change.script
                        val old=change.address.step(script)
                        ListItem(headlineContent={Text(script.name+" · "+change.address.label(script)+" · "+old.name)},
                            supportingContent={Text("横移 ${change.dx} px · 纵移 ${change.dy} px · 最低匹配分 ${(100*change.score).roundToInt()}%"+
                                if (old.targetLink!=null) "\n已关联目标，适配后将视为本地修改" else "")},
                            leadingContent={Checkbox(i in selected,enabled=ready,onCheckedChange={
                                selected=if (it) selected+i else selected-i
                            })})
                    }
                }
                if (scan.changes.isNotEmpty()) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton({selected=if (selected.isEmpty()) scan.changes.indices.toSet() else emptySet()}) {
                        Text(if(selected.isEmpty()) "全选" else "取消全选")
                    }
                    Button({undo=false;confirm=true},enabled=ready && selected.isNotEmpty()) { Text("核实并适配 ${selected.size} 处") }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Text(if (undo) "撤销上次适配？" else "重新核对并更新范围？")},
        text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if (undo) {
                Text("将恢复这些脚本的上一版本。任一脚本已编辑则全部取消。")
                last.forEach { Text(it.name) }
            } else {
                Text("请保持游戏画面不变。再次取两帧核实，保留原触点、模板和完成条件。不会点击或增加实测成功记录。")
                selected.sorted().forEach { index -> plan?.changes?.get(index)?.let {
                    Text(it.script.name+" · "+it.address.label(it.script))
                } }
            }
        } },
        confirmButton={ TextButton({
            val apply=if (undo) null else checkNotNull(plan)
            close()
            host.refreshLayout(game,apply,selected,last)
        },enabled=ready) { Text(if (undo) "确认撤销" else "确认适配") } },
        dismissButton={TextButton({confirm=false}) { Text("取消") }})
}

package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.DebugPoint
import com.konpaku.autoapp.engine.Player
import com.konpaku.autoapp.engine.resultMarker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Breakpoints are deliberately local to a run, never inherited by scheduled jobs. */
@Composable
internal fun DebugSetup(script: Script, close: () -> Unit, start: (Set<Int>,Int) -> Unit) {
    var from by remember(script) { mutableIntStateOf(script.steps.indexOfFirst { it.enabled }) }
    var stops by remember(script) { mutableStateOf(emptySet<Int>()) }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=close) { Text("取消") }
            Text("运行调试",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Button(enabled=from>=0,onClick={ start(stops,from) }) { Text("开始调试") }
        }
        Text("调试会实际操作游戏。只跑一轮，关闭自动重试与辅助脚本，不记为日常完成。",
            Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("起点",Modifier.width(56.dp),style=MaterialTheme.typography.labelLarge)
            Text(if (from<0) "没有启用的步骤" else if (stops.isEmpty()) "未设断点，在起点暂停"
                else "在所选 ${stops.size} 步执行前暂停",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={stops=emptySet()},enabled=stops.isNotEmpty()) { Text("清空") }
            Text("断点",Modifier.width(44.dp),style=MaterialTheme.typography.labelLarge)
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(script.steps) { i,step ->
                val eligible = step.enabled && i>=from
                val toggle = { stops = if (i in stops) stops-i else stops+i }
                Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(selected=i==from,enabled=step.enabled,onClick={
                        from=i
                        stops=stops.filterTo(mutableSetOf()) { it>=i }
                    })
                    Text("${i+1}  ${step.name}",Modifier.weight(1f).clickable(enabled=eligible,onClick=toggle)
                        .padding(vertical=12.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                        color=if (eligible) LocalContentColor.current else MaterialTheme.colorScheme.outline)
                    Checkbox(i in stops,{toggle()},enabled=eligible)
                }
            }
        }
    }
}

private data class DebugView(val thumbnail: Bitmap, val result: FrameInspection)

private suspend fun liveView(host: AutoApp, point: DebugPoint): DebugView {
    val input = captureForEditor(host,point.script.game)
    var keep = false
    try {
        val step = point.step
        val marker = if (step.verifyResult) step.resultMarker(point.next) else null
        val observation = when {
            point.dispatched && marker == null -> FrameInspection(false,"触控已发出，无结果标志。继续将结束调试以防重复")
            step.kind==Kind.LOOP -> FrameInspection(false,"循环容器将进入第一个启用的子步骤")
            step.kind==Kind.STOP -> FrameInspection(false,"这是停止指令")
            else -> inspectFrame(host,point.script,step.copy(outcome=marker),input,point.dispatched)
        }
        val resized = withContext(Dispatchers.Default) {
            val longest = maxOf(input.width,input.height)
            if (longest<=900) input else Bitmap.createScaledBitmap(input,
                (input.width*900/longest).coerceAtLeast(1),(input.height*900/longest).coerceAtLeast(1),true)
        }
        keep = resized===input
        return DebugView(resized,observation)
    } finally { if (!keep) input.recycle() }
}

/** Inspection never calls the touch dispatcher. Only the explicit commands below can resume. */
@Composable
internal fun DebugPanel(
    host: AutoApp, player: Player, point: DebugPoint, close: () -> Unit, edit: (DebugPoint) -> Unit
) {
    var view by remember(point) { mutableStateOf<DebugView?>(null) }
    var issue by remember(point) { mutableStateOf("") }
    var confirmSkip by remember(point) { mutableStateOf(false) }
    var actionError by remember(point) { mutableStateOf("") }
    fun active() = host.player===player && host.paused && player.debugPoint===point
    fun command(block: ()->Unit) {
        if (!active()) { close(); return }
        try {
            block()
            host.togglePause()
            close()
        } catch (e:IllegalStateException) { actionError=e.message ?: "调试状态已改变" }
    }
    LaunchedEffect(point,host.paused,host.player) {
        if (!active()) { close(); return@LaunchedEffect }
        if (point.restricted) { issue="请手动处理受限画面"; return@LaunchedEffect }
        while (isActive && active()) {
            try {
                val snapshot=liveView(host,point)
                if (!active()) break
                view=snapshot
                issue=""
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                view=null
                issue=e.message ?: "取图失败"
            }
            delay(800)
        }
        close()
    }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=close) { Text("返回") }
            Text("第 ${point.index+1} 步" + (if(point.nested) " · 子步骤" else "") + "  ${point.step.name}",
                Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
            TextButton(onClick={ if (active()) host.stopAction(); close() }) { Text("停止",color=MaterialTheme.colorScheme.error) }
        }
        Text(if (point.dispatched) "已尝试发送触控 · 只复查结果" else "尚未发送触控 · 实时只识别",
            Modifier.padding(horizontal=12.dp,vertical=4.dp),style=MaterialTheme.typography.bodySmall)
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xff141b20)),contentAlignment=Alignment.Center) {
            val render = view
            if (render==null) Text(issue.ifEmpty { "正在读取虚拟屏…" },color=Color.White)
            else {
                val game = point.script.game
                Box(Modifier.aspectRatio(game.width.toFloat()/game.height)) {
                    Image(render.thumbnail.asImageBitmap(),"实时识别画面",Modifier.fillMaxSize(),
                        contentScale=ContentScale.FillBounds)
                    Canvas(Modifier.matchParentSize()) {
                        val sx = size.width/game.width
                        val sy = size.height/game.height
                        val hit = render.result
                        hit.box?.let {
                            drawRect(if (hit.success) Color(0xff63f5b7) else Color(0xffffc347),
                                Offset(it.left*sx,it.top*sy),Size((it.right-it.left)*sx,(it.bottom-it.top)*sy),
                                style=Stroke(2.dp.toPx()))
                        }
                        if (hit.x!=null && hit.y!=null) {
                            val center=Offset(hit.x*sx,hit.y*sy)
                            drawCircle(Color.Black,7.dp.toPx(),center,style=Stroke(4.dp.toPx()))
                            drawCircle(Color.Yellow,7.dp.toPx(),center,style=Stroke(2.dp.toPx()))
                        }
                    }
                }
            }
        }
        Text(actionError.ifBlank { issue.ifBlank { view?.result?.summary.orEmpty() } },
            Modifier.padding(horizontal=12.dp,vertical=6.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
            style=MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=10.dp,vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={ command {} }) { Text("继续") }
            OutlinedButton(onClick={ command { player.debugSingle(point) } }) { Text("单步") }
            TextButton(onClick={confirmSkip=true},enabled=point.canSkip) { Text("跳过") }
            TextButton(enabled=point.canEdit,onClick={ if (active()) edit(point) }) { Text("修复当前目标") }
        }
    }
    if (confirmSkip) AlertDialog(
        onDismissRequest={confirmSkip=false},title={Text("跳过第 ${point.index+1} 步？")},
        text={Text("本次调试不执行当前步，在下一步暂停。脚本内容保持不变。")},
        confirmButton={TextButton(onClick={confirmSkip=false;command { player.debugSkip(point) }}) { Text("跳过并暂停") }},
        dismissButton={TextButton(onClick={confirmSkip=false}) { Text("取消") }}
    )
}

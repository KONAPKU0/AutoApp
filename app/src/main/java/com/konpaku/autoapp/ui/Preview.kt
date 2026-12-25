package com.konpaku.autoapp.ui

import android.content.res.Configuration
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Game
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun Preview(host:AutoApp, g:Game, onRotate:(Boolean)->Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black),contentAlignment=Alignment.Center) {
            // Always fit the game in the full display. Opening controls never resizes the surface.
            AndroidView(modifier=Modifier.aspectRatio(g.width.toFloat()/g.height),factory={ context ->
                SurfaceView(context).apply {
                    holder.addCallback(object:SurfaceHolder.Callback {
                        override fun surfaceCreated(holder:SurfaceHolder) = host.attach(holder.surface)
                        override fun surfaceChanged(holder:SurfaceHolder,format:Int,w:Int,h:Int) = host.attach(holder.surface)
                        override fun surfaceDestroyed(holder:SurfaceHolder) {
                            if(host.player==null || host.paused || host.inserting) host.cancelTouch()
                            host.attach(null)
                        }
                    })
                    val pointers = PointerMap()
                    setOnTouchListener { view,e ->
                        if(!host.canTouch) return@setOnTouchListener true
                        fun send(i:Int,action:Int) {
                            val p = e.getPointerId(i)
                            val contact = pointers.slot(p,action)
                            if(contact < 0) return
                            host.touch(action, mapPixel(e.getX(i),view.width,g.width),
                                mapPixel(e.getY(i),view.height,g.height),contact)
                        }
                        when(e.actionMasked) {
                            MotionEvent.ACTION_DOWN,MotionEvent.ACTION_POINTER_DOWN -> send(e.actionIndex,0)
                            MotionEvent.ACTION_UP,MotionEvent.ACTION_POINTER_UP -> send(e.actionIndex,1)
                            MotionEvent.ACTION_MOVE -> repeat(e.pointerCount) { send(it,2) }
                            MotionEvent.ACTION_CANCEL -> { pointers.clear(); host.cancelTouch() }
                        }
                        true
                    }
                }
            })
        PreviewControls(host,onRotate)
    }
}

@Composable
private fun PreviewControls(host: AutoApp, onRotate:(Boolean)->Unit) {
    var adapt by remember(host.game) { mutableStateOf(false) }
    if (adapt && !host.active) host.game?.let { LayoutDialog(host,it) { adapt=false } }
    var pages by remember { mutableStateOf(false) }
    if (pages && !host.active) host.game?.let { PageLibrary(host,it,null) { pages = false } }
    var review by remember(host.paused) { mutableStateOf(false) }
    val debugPlayer = host.player?.takeIf { it.debugging && host.paused }
    val point = debugPlayer?.debugPoint
    var debugOpen by remember(debugPlayer,point) { mutableStateOf(point != null) }
    var fixing by remember(debugPlayer,point) { mutableStateOf(false) }
    if (debugPlayer != null && point != null && debugOpen) {
        if (fixing && point.canEdit) {
            RecognitionEditor(host,point.script,point.index,point.step.outcome,
                dismiss = { fixing = false }, onDelete = {}, onSave = {}, repair = { replacement ->
                    host.repairDebug(point,replacement)
                    fixing = false
                    debugOpen = false
                })
        } else DebugPanel(host,debugPlayer,point,close = { debugOpen = false },edit = { fixing = true })
    }
    val script = host.inProgress
    if (review && script != null) PausedFailure(host,script) { review = false }
    var expanded by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    if (guide) RecordingGuide(host, close = { guide = false }) {
        host.beginRecording()
        expanded = false
    }
    var drag by remember { mutableFloatStateOf(0f) }
    val paused = host.paused
    val recording = host.recorder != null
    var waitingSince by remember(host.recorder, host.steps, paused) { mutableLongStateOf(0L) }
    var flagged by remember(host.recorder,host.steps) { mutableStateOf("") }
    val pending = host.pendingTap
    var deciding by remember(pending) { mutableStateOf(false) }
    if (pending != null && deciding) PendingTapDialog(host,pending) { deciding = false }
    val receipt = host.canReviseReceipt
    var checking by remember(paused) { mutableStateOf<com.konpaku.autoapp.engine.ReceiptPoint?>(null) }
    checking?.let { point ->
        if (paused && host.inProgress === point.script && host.player?.receiptPoint === point) {
            ReceiptEditor(host,point) { checking = null }
        }
    }
    val insertion = host.canInsert
    var liveEdit by remember(paused) { mutableStateOf<com.konpaku.autoapp.engine.InsertionPoint?>(null) }
    var keepEdit by remember(paused) { mutableStateOf(false) }
    val edit = liveEdit
    if (paused && edit != null && host.inProgress === edit.script) {
        RecognitionEditor(host,edit.block,edit.address.index,edit.target.outcome,position=edit.address.label(edit.script),
            dismiss={liveEdit=null}, onDelete=null,onSave={},repair={ replacement ->
                host.repairPaused(edit,replacement,keepEdit)
                liveEdit=null
            }, keepRepair=keepEdit,onKeepRepair={keepEdit=it})
    }
    var finish by remember(host.inserting) { mutableStateOf(false) }
    var demonstration by remember(host.player) { mutableStateOf<com.konpaku.autoapp.engine.LiveNotice?>(null) }
    demonstration?.let { demo ->
        if (paused && host.player?.insertionPoint === demo.point && host.inProgress === demo.point.script) {
            LiveNoticeDialog(host,demo) { demonstration = null }
        } else LaunchedEffect(demo) { demonstration = null }
    }
    if (finish && host.inserting) {
        var optional by remember { mutableStateOf(true) }
        var keep by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { finish = false },
            title = { Text("结束现场补录") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    host.recordingPoint?.let { Text(it.address.label(it.script) + " · " + it.target.name) }
                    Text("请先回到原步骤的目标画面。本轮不会重放刚示范的操作，核对失败时补录独立保存。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(keep, onCheckedChange = { keep = it })
                        Text("插入当前步骤之前，保存到脚本并用于以后各轮")
                    }
                    if (!keep) Text("仅本轮使用，继续后不改动原脚本。")
                    if (keep) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(optional, onCheckedChange = { optional = it })
                        Text("以后等 3 秒仍未出现首个目标，就跳过这段补录")
                    }
                    if (host.steps == 1 && host.recordingPoint?.nested == false) {
                        HorizontalDivider()
                        Text("只关闭了一次临时公告？可单独核对这次示范。不会插入原脚本，也不会自动继续。",style=MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            finish = false
                            host.finishSupplement(false,asNotice={ demonstration = it })
                        }) { Text("识别为关窗示范") }
                    }
                }
            },
            confirmButton = {
                Button({ finish = false; host.finishSupplement(optional,keep=keep) }) { Text("核对并继续") }
            },
            dismissButton = {
                TextButton({ finish = false; host.finishSupplement(false,saveOnly=true) }) { Text("仅另存，保持暂停") }
            },
        )
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val dot = when {
        paused -> Color(0xffffc569)
        recording -> Color(0xffff746a)
        else -> Color(0xffade875)
    }
    LaunchedEffect(paused) { if (paused) expanded = true }
    LaunchedEffect(expanded, paused, recording, host.active) {
        if (expanded && !paused) {
            delay(5500)
            expanded = false
        }
    }
    // The overlay is a sibling of the game. Even a touch in between controls stays here.
    BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding().padding(6.dp)) {
        if (waitingSince != 0L) {
            // Keep sampling the final result without forwarding any touches into the game.
            var captured by remember(waitingSince) { mutableStateOf(false) }
            LaunchedEffect(waitingSince) {
                while (true) {
                    captured = host.recorder?.targetCaptured(waitingSince) == true
                    delay(130)
                }
            }
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            })
            Row(Modifier.align(Alignment.TopCenter).background(Color(0xef11201c),RoundedCornerShape(23.dp))
                .padding(horizontal=12.dp).horizontalScroll(rememberScrollState()),
                verticalAlignment=Alignment.CenterVertically) {
                Text(if (captured) "等待目标页 · 已屏蔽触控" else "采集中…",color=Color.White,fontSize=13.sp)
                Control("取消等待",{ waitingSince=0L; expanded=true })
                Control("先保存，稍后检查",{
                    if (host.recorder?.saveForReview() == true) {
                        waitingSince=0L
                        host.stopAction()
                    }
                })
                if (captured) Control("已到达，结束录制",{
                    if (host.recorder?.freezeTarget(waitingSince) == true) {
                        waitingSince=0L
                        host.stopAction()
                    }
                },true)
            }
        } else if (!expanded) {
            if (recording && !paused) RecordingHint(host, Modifier.align(Alignment.TopCenter))
            val limit = with(LocalDensity.current) { ((maxHeight - 48.dp) / 2).toPx().coerceAtLeast(0f) }
            Box(Modifier.align(Alignment.CenterEnd)
                .offset { IntOffset(0, drag.coerceIn(-limit, limit).roundToInt()) }
                .size(48.dp)
                .pointerInput(limit) {
                    detectVerticalDragGestures { change, amount ->
                        change.consume()
                        drag = (drag + amount).coerceIn(-limit, limit)
                    }
                }
                .clickable(onClickLabel = "展开控制栏") { expanded = true },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(35.dp).background(Color(0xb51b2a27), CircleShape), contentAlignment=Alignment.Center) {
                    Icon(Icons.Default.Menu, "录制与回放控制", tint=Color.White, modifier=Modifier.size(19.dp))
                    Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(8.dp).background(dot,CircleShape))
                }
            }
        } else {
            val narrow = recording || maxWidth < (if (host.active) 680.dp else 760.dp)
            val actions: @Composable () -> Unit = {
                if(host.active) {
                    if (point != null) Control("调试",{debugOpen=true})
                    else if (debugPlayer == null && paused && !recording && host.player?.lastFailure?.isNotBlank()==true)
                        Control("诊断",{review=true})
                    if (recording && !host.inserting && host.steps > 0) {
                        Control("撤销上一步", { host.undoGesture();flagged="" })
                        Control(flagged.ifEmpty { "标记上一步" }, {
                            val n=host.recorder?.flagLastTap() ?: 0
                            flagged=if (n>0) "已标记第 ${n} 步" else "仅支持点击"
                        })
                    }
                    Control(if(paused) "继续" else "暂停", { host.togglePause(); expanded = !paused })
                    if (pending != null) Control("手动处理",{ deciding = true })
                    if (receipt != null) Control("修改完成条件",{ checking = receipt })
                    if (insertion != null) {
                        Control("修复",{ liveEdit=insertion })
                        Control(if (insertion.nested) "补录" else "补录 / 关窗",{ host.recordMissing(insertion); expanded=false })
                    }
                    if (recording && !paused && !host.inserting && host.steps > 0 && host.recorder?.canWaitForTarget() == true)
                        Control("等目标页再结束",{ waitingSince=android.os.SystemClock.uptimeMillis() })
                    if (host.inserting) Control("结束补录",{ finish = true },true)
                    else Control(if(recording) "结束录制" else "停止",host::stopAction,true)
                } else {
                    Control("设为主页",host::learnHome)
                    Control("页面库",{ pages = true })
                    Control("改版适配",{ adapt=true })
                    Control("关闭游戏",host::closeGame)
                    Control("开始录制", {
                        if (host.needsRecordingGuide()) guide = true
                        else {
                            host.beginRecording()
                            expanded = false
                        }
                    },true)
                }
            }
            Column(Modifier.align(Alignment.TopCenter).widthIn(max=720.dp).fillMaxWidth()
                .clip(RoundedCornerShape(23.dp)).background(Color(0xef11201c))
                .clickable { expanded=false }) {
              Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=host::foldPreview) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack,"收起预览",tint=Color.White)
                }
                Box(Modifier.size(8.dp).background(dot,CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(if(recording) host.status + " · " + host.steps + " 步" else host.status,
                    Modifier.weight(1f).padding(vertical=6.dp),color=Color.White,fontSize=13.sp,
                    lineHeight=17.sp,maxLines=if(paused) 4 else 2,overflow=TextOverflow.Ellipsis)
                if (host.canIdle) Control("息屏挂机",host::enterIdle)
                Control(if (landscape) "竖屏" else "横屏", { onRotate(!landscape) })
                if (!narrow) actions()
                IconButton(onClick={expanded=false}) {
                    Icon(Icons.Default.Close,"隐藏控制栏", tint=Color.White)
                }
              }
              if (narrow) Row(Modifier.fillMaxWidth().padding(bottom=10.dp).horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.Center) { actions() }
            }
        }
    }
}

@Composable
private fun Control(label:String,onClick:()->Unit,accent:Boolean=false) {
    Text(label,Modifier.padding(start=6.dp).clip(CircleShape)
        .background(if(accent) Color(0xffbeef8f) else Color(0xff263833))
        .clickable(onClick=onClick).padding(horizontal=15.dp,vertical=8.dp),
        color=if(accent) Color(0xff153b2f) else Color.White,fontWeight=FontWeight.SemiBold,fontSize=13.sp)
}

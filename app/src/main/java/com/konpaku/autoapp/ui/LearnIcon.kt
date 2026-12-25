package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.sameIconPage
import com.konpaku.autoapp.vision.optimizeIcon
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keep the old crop when picked inside it. Otherwise the user's point defines a new local crop. */
internal fun learnBox(game: Game, old: Region?, x: Int, y: Int): Region {
    require(x in 0 until game.width && y in 0 until game.height)
    if (old != null && old.left >= 0 && old.top >= 0 && old.right <= game.width && old.bottom <= game.height &&
        x in old.left until old.right && y in old.top until old.bottom &&
        old.right-old.left in 16..240 && old.bottom-old.top in 10..240) return old
    val w = (old?.let { it.right-it.left } ?: 72).coerceIn(32,128).coerceAtMost(game.width)
    val h = (old?.let { it.bottom-it.top } ?: 72).coerceIn(32,128).coerceAtMost(game.height)
    val l = (x-w/2).coerceIn(0,game.width-w)
    val t = (y-h/2).coerceIn(0,game.height-h)
    return Region(l,t,l+w,t+h)
}

private data class Learned(val draft:RecognitionRule,val detail:String)

private suspend fun learnIcon(host:AutoApp, script:Script, step:Step, old:RecognitionRule,
    frames:List<Bitmap>, x:Int, y:Int): Learned = withContext(Dispatchers.Default) {
    val primary = frames.first()
    val box = learnBox(script.game,old.imageBox,x,y)
    val replacement = validateCrop(host,script,step,primary,box,false)
    val loaded = mutableListOf<Bitmap>()
    try {
        val prior = step.before.takeIf { it.isNotBlank() }?.let {
            BitmapFactory.decodeFile(host.store.file(script,it).path)
        }
        if (prior != null) loaded += prior
        for (jpeg in host.store.reviewSamples.forStep(script,step)) {
            if (loaded.size >= 3) break
            BitmapFactory.decodeByteArray(jpeg,0,jpeg.size)?.let { loaded += it }
        }
        val samples = (frames.drop(1)+loaded).filter {
            !it.sameAs(primary) && sameIconPage(primary,it,box)
        }
        val raw = old.withImage(replacement,box).copy(x=x,y=y,enhance=Enhancement())
        val profile = host.vision.optimizeIcon(primary,box,samples,replacement.region,threshold=old.threshold)
        val candidate = if (profile == null) raw else raw.copy(enhance=profile.settings,
            maskReport=MaskReport(profile.settings,raw.region,raw.threshold,profile.method,
                profile.scores,profile.originalScores))
        val proposed = candidate.applyTarget(step)
        var passed = 0
        for (frame in frames) {
            ensureActive()
            val check = inspectFrame(host,script,proposed,frame,false,candidate.draftImages)
            require(check.success && check.x?.let { abs(it-x)<=6 }==true &&
                check.y?.let { abs(it-y)<=6 }==true) { "现场未能稳定命中选定位置，请重选图标或等动画结束再连采。" }
            passed++
        }
        // A changed skin can match the new crop and still fail on the source. Report this separately.
        val recorded = if (prior == null) "无录制图" else {
            val checked = inspectFrame(host,script,proposed,prior,false,candidate.draftImages)
            if (checked.success && checked.x?.let { abs(it-x)<=6 }==true && checked.y?.let { abs(it-y)<=6 }==true)
                "录制图也命中" else "录制图未命中该位置，旧画面可能失效"
        }
        val summary = if (profile == null) "局部原图" else
            "${profile.method} · ${profile.scores.size} 张对齐图最低分 ${(profile.scores.min()*100).roundToInt()}%"
        val witnesses = frames.take(2).map { frame ->
            val bytes = java.io.ByteArrayOutputStream()
            check(frame.compress(Bitmap.CompressFormat.PNG,100,bytes))
            bytes.toByteArray()
        }
        Learned(candidate.copy(crop=replacement.copy(learnedSource=witnesses)),"$summary · 选定画面 $passed/${frames.size} 命中 · $recorded")
    } finally { loaded.forEach { it.recycle() } }
}

@Composable
internal fun LearnIconButton(host:AutoApp,script:Script,index:Int,step:Step,rule:RecognitionRule,
    apply:(RecognitionRule)->Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton({ open=true }) { Text("点选正确图标 · 现场学习") }
    if (!open) return
    val scope = rememberCoroutineScope()
    var frames by remember { mutableStateOf(emptyList<Bitmap>()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var point by remember { mutableStateOf<Pair<Int,Int>?>(null) }
    var learned by remember { mutableStateOf<Learned?>(null) }
    var source by remember { mutableStateOf("") }
    val failure by produceState<String?>(null,script,index) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                host.store.incidentFor(script,StepAddress(index))
            }.getOrNull()
        }
    }
    fun run(block:suspend ()->Unit) {
        if (busy) return
        busy=true
        learned=null
        status=""
        scope.launch {
            try { block() }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) { status=e.message ?: "分析失败，请重新选择" }
            finally { busy=false }
        }
    }
    fun load(live:Boolean) = run {
        point=null
        frames=emptyList()
        if (live) {
            val display=host.displayId
            val burst = mutableListOf<Bitmap>()
            repeat(3) {
                if (it>0) delay(350)
                burst += captureForEditor(host,script.game)
                check(host.displayId==display) { "虚拟屏已改变" }
            }
            frames=burst
            source="现场连采 3 张"
        } else {
            frames=listOf(SampleSource("失败现场",requireNotNull(failure)).load(host,script))
            source="上次失败画面"
        }
    }
    FullEditorDialog(close = { open=false }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton({ open=false }) { Text("取消") }
            TextButton({ load(false) },enabled=!busy && failure!=null) { Text("上次失败") }
            TextButton({ load(true) },enabled=!busy) { Text("现场连采") }
            val box=rule.imageBox
            val samePosition=box!=null && point?.let { (x,y) ->
                x in box.left until box.right && y in box.top until box.bottom
            }==true
            if (rule.mode==MatchMode.IMAGE && samePosition && rule.group?.extra.orEmpty().size<3)
                FilledTonalButton({
                    run {
                        val extra=rule.extendGroup(host,script,index,step,frames.first(),null)
                        val proposed=extra.applyTarget(step)
                        for (frame in frames.drop(1)) {
                            val hit=inspectFrame(host,script,proposed,frame,false,extra.draftImages)
                            require(hit.success && hit.x?.let { abs(it-rule.x)<=6 }==true &&
                                hit.y?.let { abs(it-rule.y)<=6 }==true) { "现场连采未稳定命中原触点，请重新选择。" }
                        }
                        apply(extra)
                        open=false
                    }
                },enabled=!busy) { Text("保留原图并追加") }
            Button({ learned?.let { apply(it.draft); open=false } },enabled=learned!=null && !busy) { Text("替换原模板") }
        }
        val frame = frames.firstOrNull()
        if (frame!=null) Box(Modifier.weight(1f).fillMaxWidth()) {
            FrameSurface(frame,FrameTool.POINT,emptyList(),point?.let {
                learnBox(script.game,rule.imageBox,it.first,it.second)
            },point?.first,point?.second,{},{}) { x,y ->
                run {
                    point=x to y
                    learned=learnIcon(host,script,step,rule,frames,x,y)
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.heightIn(max=108.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
            Text(if (frame==null) "选择上次失败或现场连采。点一下正确图标即可重新取图和计算蒙版，不会操作游戏。"
                else "$source · 点在原图标内可追加同位置外观，共用蒙版和原触点。替换会重设模板、蒙版、搜索范围和触点。保存才生效。",
                style=MaterialTheme.typography.bodySmall)
            if (status.isNotBlank()) Text(status,color=MaterialTheme.colorScheme.error)
            learned?.let { Text(it.detail) }
        }
    }
}

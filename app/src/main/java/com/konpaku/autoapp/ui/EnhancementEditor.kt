package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.Binarize
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.vision.ocrPresets
import com.konpaku.autoapp.vision.recommendOcr
import com.konpaku.autoapp.vision.suggestMask
import kotlinx.coroutines.*
import kotlin.math.roundToInt

private enum class MaskTool(val caption: String) {
    NONE("查看"), RECT("矩形"), BRUSH("画笔"), ERASE("橡皮擦"), PICK("取色")
}

internal fun MaskGrid.overlay(): Bitmap {
    val cells = IntArray(MaskGrid.WIDTH * MaskGrid.HEIGHT) { if (masked(it)) 0xaadc315b.toInt() else 0 }
    return Bitmap.createBitmap(cells,MaskGrid.WIDTH,MaskGrid.HEIGHT,Bitmap.Config.ARGB_8888)
}

@Composable
internal fun EnhancementEditor(
    vision: Vision, source: Bitmap, initial: Enhancement, template: Boolean,
    alternatives: List<Bitmap> = emptyList(), expected: String = "", capture: (suspend () -> Bitmap)? = null,
    onDismiss: () -> Unit, onSave: (Enhancement) -> Unit
) {
    var filters by remember { mutableStateOf(initial.copy(mask="")) }
    val history = remember { mutableStateListOf(MaskGrid.decode(initial.mask)) }
    var pending by remember { mutableStateOf<MaskGrid?>(null) }
    val mask = pending ?: history.last()
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var words by remember { mutableStateOf(emptyList<Label>()) }
    var notice by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var compare by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var tool by remember { mutableStateOf(MaskTool.NONE) }
    var radius by remember { mutableIntStateOf(6) }
    var advanced by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun commit(next: MaskGrid) {
        pending = null
        if (next.encode() == history.last().encode()) return
        if (history.size >= 32) history.removeAt(0)
        history.add(next)
        notice = ""
    }
    fun update(next: Enhancement) {
        filters = next
        compare = false
        notice = ""
        tool = MaskTool.NONE
    }
    fun request(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "无法生成建议" }
            finally { busy = false }
        }
    }
    suspend fun propose(images: List<Bitmap>) {
        val proposal = withContext(Dispatchers.Default) {
            MaskGrid.decode(suggestMask(source,images))
        }
        if (proposal.covered == 0) {
            notice = "没有找到局部变化，请使用同一页面、相同位置的另一帧"
            return
        }
        val next = history.last().union(proposal)
        if (!next.usable) { notice = "变化太多，请手动框选"; return }
        commit(next)
        notice = "红色区域将被忽略，核对后再应用。若遮住了按钮状态，请用橡皮擦恢复。"
    }
    LaunchedEffect(source,filters) {
        ready = false
        failure = ""
        words = emptyList()
        delay(180)
        try {
            preview = if (filters.imageActive) withContext(Dispatchers.Default) {
                vision.enhancedPreview(source,filters)
            } else source
            words = withContext(Dispatchers.Default) { vision.readEnhanced(source,null,filters) }
            ready = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.message ?: "增强失败，请还原设置" }
    }
    FullEditorDialog(close = onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=onDismiss) { Text("取消") }
            Text(if (template) "图片增强与遮罩" else "局部文字增强",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Button(enabled=mask.usable && pending==null && ready && !busy, onClick={
                val maskString = if (template) mask.encode() else ""
                val chosen = when {
                    !template -> filters.withoutAutoMask()
                    maskString == initial.mask -> filters.copy(mask = maskString, autoMaskDisabled = initial.autoMaskDisabled)
                    maskString.isEmpty() -> filters.withoutAutoMask().copy(autoMaskDisabled = true)
                    else -> filters.copy(mask = maskString, autoMaskDisabled = true)
                }
                if (!template) onSave(chosen)
                else request {
                    val sample = withContext(Dispatchers.Default) {
                        vision.matchEnhanced(source,source,null,chosen)
                    }
                    check(sample != null && sample.score >= .95f) { "处理后模板缺少有效特征，请调整遮罩或还原设置" }
                    onSave(chosen)
                }
            }) { Text("应用") }
        }
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.horizontalScroll(rememberScrollState())) {
                    FilterChip(!compare,{ compare=false },label={ Text("增强预览") })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(compare,{ compare=true },label={ Text("原图对照") })
                    if (template) Text("  忽略 ${mask.percent}%",color=if (mask.usable) LocalContentColor.current else MaterialTheme.colorScheme.error)
                    if (!ready && failure.isEmpty()) Text("  识别中…")
                }
                MaskCanvas(source,if (compare || tool==MaskTool.PICK) source else preview ?: source,
                    if (template) mask else MaskGrid.empty,if (busy) MaskTool.NONE else tool,radius/100f,
                    Modifier.fillMaxWidth().weight(1f),onColor={ update(filters.copy(color=it)) },
                    onDraw={ pending=it },onCommit=::commit)
                Text(if (tool==MaskTool.PICK) "在原图点选要保留的颜色" else if (!ready) failure
                    else words.take(4).joinToString("  ") { "${it.text} ${(it.score*100).roundToInt()}%" }
                        .ifEmpty { "未识别出文字，图片模板仍可使用" },
                    style=MaterialTheme.typography.bodySmall,maxLines=2,modifier=Modifier.padding(vertical=6.dp))
            }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                if (notice.isNotBlank()) Text(notice,style=MaterialTheme.typography.bodySmall)
                if (!mask.usable) Text("遮罩超过 75%，请撤销或擦掉一部分",color=MaterialTheme.colorScheme.error)
                if (template) {
                    Text("红色遮罩仅影响模板匹配",style=MaterialTheme.typography.titleSmall)
                    ChipRow {
                        for (mode in MaskTool.entries.filter { it != MaskTool.PICK }) {
                            FilterChip(tool==mode,{ tool=mode },label={ Text(mode.caption) })
                        }
                        TextButton(enabled=history.size>1,onClick={ history.removeAt(history.lastIndex); notice="" }) { Text("撤销") }
                        TextButton(enabled=mask.covered>0,onClick={ commit(MaskGrid.empty) }) { Text("清空") }
                    }
                    if (tool==MaskTool.BRUSH || tool==MaskTool.ERASE) {
                        Level("笔刷半径",radius,2..25) { radius=it }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        OutlinedButton(enabled=!busy,onClick={
                            if (alternatives.isEmpty()) notice="没有同位置录制帧，可在同一页面补拍或手动涂抹"
                            else request { propose(alternatives) }
                        }) { Text("叠加变化区域") }
                        if (capture!=null) TextButton(enabled=!busy,onClick={
                            request {
                                val other = capture()
                                try { propose(listOf(other)) } finally { other.recycle() }
                            }
                        }) { Text("与虚拟屏对比") }
                    }
                    if (words.isNotEmpty()) {
                        Text("点选需要忽略的文字",style=MaterialTheme.typography.bodySmall)
                        ChipRow {
                            for (word in words) {
                                AssistChip(onClick={
                                    val r = word.box
                                    commit(mask.rectangle(r.left.toFloat()/source.width,r.top.toFloat()/source.height,
                                        r.right.toFloat()/source.width,r.bottom.toFloat()/source.height))
                                },label={ Text(word.text) })
                            }
                        }
                    }
                    HorizontalDivider()
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("增强预设",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                    TextButton(enabled=!busy,onClick={ request {
                        val option = requireNotNull(vision.recommendOcr(source,expected)) {
                            if (expected.isBlank()) "未识别到可靠文字，图标可保留原图" else "没有读到目标文字，请缩小范围或改用图片"
                        }
                        update(option.second)
                        notice = "按局部 OCR 推荐「${option.first}」，应用前请核对文字"
                    } }) { Text(if (busy) "分析中…" else "智能推荐") }
                }
                ChipRow {
                    ocrPresets.forEach { (title,preset) ->
                        FilterChip(filters==preset, { update(preset) },label={ Text(title) })
                    }
                }
                TextButton(onClick={ advanced=!advanced }) { Text(if (advanced) "收起参数" else "手动调节增强参数") }
                if (advanced) FilterControls(filters,tool==MaskTool.PICK,
                    pick={ tool=if (tool==MaskTool.PICK) MaskTool.NONE else MaskTool.PICK },change=::update)
                Text("只增强此处的识别。模板和搜索区域同步处理，点击前仍会检查原始画面。建议用另一帧试识别。",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal=12.dp)) {
            if (maxWidth > maxHeight) Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                canvas(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.weight(1f).fillMaxHeight())
            } else Column {
                canvas(Modifier.fillMaxWidth().weight(.42f))
                controls(Modifier.fillMaxWidth().weight(.58f))
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp), content=content)
}

@Composable
private fun Level(title:String, value:Int, range:IntRange, change:(Int)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("$title  $value",Modifier.widthIn(min=95.dp),style=MaterialTheme.typography.bodyMedium)
        Slider(value.toFloat(),{ change(it.roundToInt()) },Modifier.weight(1f),
            valueRange=range.first.toFloat()..range.last.toFloat(),
            steps=if(range.last-range.first<10) range.last-range.first-1 else 0)
    }
}

@Composable
private fun FilterControls(p: Enhancement, picking:Boolean, pick:()->Unit, change:(Enhancement)->Unit) {
    Level("放大倍数",p.scale,1..4) { change(p.copy(scale=it)) }
    Level("对比度",p.contrast,50..250) { change(p.copy(contrast=it)) }
    ChipRow {
        FilterChip(p.gray,{change(p.copy(gray=!p.gray))},label={Text("灰度")})
        FilterChip(p.clahe,{change(p.copy(clahe=!p.clahe))},label={Text("局部对比")})
        FilterChip(p.denoise,{change(p.copy(denoise=!p.denoise))},label={Text("去噪")})
        FilterChip(p.sharpen,{change(p.copy(sharpen=!p.sharpen))},label={Text("锐化")})
        FilterChip(p.invert,{change(p.copy(invert=!p.invert))},label={Text("反色")})
    }
    ChipRow {
        val labels = listOf("不二值化","固定阈值","自动阈值","自适应")
        Binarize.entries.forEach { method ->
            FilterChip(p.binary==method,{change(p.copy(binary=method))},label={Text(labels[method.ordinal])})
        }
    }
    if (p.binary==Binarize.FIXED) Level("阈值",p.threshold,0..255) { change(p.copy(threshold=it)) }
    Level("细 ← 粗",p.stroke,-2..2) { change(p.copy(stroke=it)) }
    if (p.stroke!=0) ChipRow {
        for ((title,dark) in listOf("自动字色" to null,"深色字" to true,"浅色字" to false)) {
            FilterChip(p.darkInk==dark,{ change(p.copy(darkInk=dark)) },label={ Text(title) })
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        FilterChip(picking,pick,label={Text("取色提取")})
        p.color?.let { rgb ->
            Box(Modifier.padding(horizontal=8.dp).size(24.dp).background(Color(rgb)))
            TextButton(onClick={ change(p.copy(color=null)) }) { Text("清除取色") }
        }
    }
    if (p.color!=null) Level("颜色容差",p.tolerance,1..150) { change(p.copy(tolerance=it)) }
}

@Composable
private fun MaskCanvas(
    source: Bitmap, preview: Bitmap, current: MaskGrid, mode: MaskTool, radius: Float, modifier: Modifier,
    onColor: (Int)->Unit, onDraw:(MaskGrid?)->Unit, onCommit:(MaskGrid)->Unit
) {
    val latest by rememberUpdatedState(current)
    val commit by rememberUpdatedState(onCommit)
    val select by rememberUpdatedState(onColor)
    val aspect = source.width.toFloat()/source.height
    Box(modifier.background(Color(0xff171b20)),contentAlignment=Alignment.Center) {
        Box(Modifier.aspectRatio(aspect).pointerInput(mode,radius,source) {
            if (mode==MaskTool.NONE) return@pointerInput
            fun fraction(p:Offset) = Offset((p.x/size.width).coerceIn(0f,1f),(p.y/size.height).coerceIn(0f,1f))
            try {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val start = fraction(down.position)
                    if (mode==MaskTool.PICK) {
                        select(source.getPixel((start.x*source.width).toInt().coerceAtMost(source.width-1),
                            (start.y*source.height).toInt().coerceAtMost(source.height-1)))
                        return@awaitEachGesture
                    }
                    val initial = latest
                    var working = initial
                    var last = start
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id==down.id } ?: break
                        val at = fraction(pointer.position)
                        pointer.consume()
                        working = if (mode==MaskTool.RECT) initial.rectangle(start.x,start.y,at.x,at.y)
                            else working.brush(last.x,last.y,at.x,at.y,radius,aspect,mode==MaskTool.ERASE)
                        last = at
                        if (!pointer.pressed) { commit(working); break }
                        onDraw(working)
                    }
                    onDraw(null)
                }
            } finally { onDraw(null) }
        }) {
            Image(preview.asImageBitmap(),"预处理预览",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            if (current.covered>0) {
                val layer = remember(current) { current.overlay().asImageBitmap() }
                Image(layer,"忽略区域",Modifier.matchParentSize(),contentScale=ContentScale.FillBounds,
                    filterQuality=FilterQuality.None)
            }
        }
    }
}

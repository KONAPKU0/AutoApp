package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Always hosted within the secure failure dialog. Display only, never used as a target or template. */
@Composable
internal fun IncidentStrip(host:AutoApp,script:Script,record:TaskRecord,ready:Boolean,close:()->Unit) {
    val frames by produceState(emptyList<IncidentFrame>(),script,record) {
        value = withContext(Dispatchers.IO) { host.store.incidentFrames(script,record) }
    }
    if (frames.isEmpty()) return
    var index by remember(frames) { mutableIntStateOf(frames.lastIndex) }
    val frame = frames[index]
    val mark = frame.mark
    val game = script.game
    val bitmap by produceState<ImageBitmap?>(null,frame) {
        value=null
        value=withContext(Dispatchers.Default) {
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            val data=frame.bytes
            BitmapFactory.decodeByteArray(data,0,data.size,bounds)
            if (bounds.outWidth!=game.width || bounds.outHeight!=game.height ||
                game.width !in 1..2560 || game.height !in 1..2560) null
            else BitmapFactory.decodeByteArray(data,0,data.size)?.asImageBitmap()
        }
    }
    Text("异常前回看 · ${index+1} / ${frames.size}",style=MaterialTheme.typography.titleMedium)
    Text("前 ${mark.time} 毫秒 · 第 ${mark.step} 步 · ${mark.phase.title}",style=MaterialTheme.typography.bodyMedium)
    Box(Modifier.fillMaxWidth().aspectRatio(game.width.toFloat()/game.height)) {
        bitmap?.let { image ->
            Image(image,"异常前画面",Modifier.matchParentSize(),contentScale=ContentScale.FillBounds)
            Canvas(Modifier.matchParentSize()) {
                val dx=size.width/game.width
                val dy=size.height/game.height
                mark.region?.let { box ->
                    drawRect(Color.Cyan, Offset(dx*box.left,dy*box.top),
                        Size(dx*(box.right-box.left),dy*(box.bottom-box.top)),style=Stroke(2.dp.toPx()))
                }
                if (mark.x!=null && mark.y!=null) {
                    val center=Offset(dx*mark.x,dy*mark.y)
                    drawCircle(Color.Black,10.dp.toPx(),center,style=Stroke(4.dp.toPx()))
                    drawCircle(Color.Yellow,10.dp.toPx(),center,style=Stroke(2.dp.toPx()))
                }
            }
        }
    }
    if (frames.size>1) Slider(value=index.toFloat(),onValueChange={index=it.roundToInt()},
        valueRange=0f..frames.lastIndex.toFloat(),steps=frames.size-2)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        TextButton({index--},enabled=index>0) { Text("上一帧") }
        val row=mark.step-1
        TextButton(onClick={
            if (host.scripts.any { it==script }) {
                close()
                host.incidentEdit=script to row
                host.openEditor(script)
            }
        },enabled=ready && row in script.steps.indices) { Text("编辑第 ${mark.step} 步") }
        TextButton({index++},enabled=index<frames.lastIndex) { Text("下一帧") }
    }
    Text("青框为识别范围，黄圈为触点。发出触控时展示的是操作前的识别画面。只保存在本机。",
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider()
}

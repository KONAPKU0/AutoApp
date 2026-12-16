package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.vision.Label
import kotlin.math.roundToInt

@Composable
internal fun FrameSurface(
    bitmap: Bitmap, tool: FrameTool, labels: List<Label>, box: Region?, x: Int?, y: Int?,
    onWord: (Label) -> Unit, onBox: (Region?) -> Unit, onPoint: (Int, Int) -> Unit
) {
    val width = bitmap.width
    val height = bitmap.height
    val tap by rememberUpdatedState(onWord)
    val select by rememberUpdatedState(onBox)
    val point by rememberUpdatedState(onPoint)
    val candidates by rememberUpdatedState(labels)
    var sizePx by remember(bitmap) { mutableStateOf(IntSize.Zero) }
    var viewport by remember(bitmap, sizePx) { mutableStateOf(FrameViewport()) }
    val drawBox = tool == FrameTool.TEMPLATE || tool == FrameTool.AREA
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(width.toFloat() / height)
            .onSizeChanged { sizePx = it }
            .clipToBounds().pointerInput(bitmap, tool, sizePx) {
                fun px(v: Float) = viewport.x(v, size.width, width)
                fun py(v: Float) = viewport.y(v, size.height, height)
                awaitEachGesture {
                    val down = awaitFirstDown(false)
                    val start = down.position
                    var multi = false
                    var moved = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1) {
                            if (!multi && drawBox && moved) select(null)
                            multi = true
                            val center = event.calculateCentroid(useCurrent = false)
                            val pan = event.calculatePan()
                            if (center != Offset.Unspecified && center.x.isFinite() && center.y.isFinite()) {
                                viewport = viewport.adjust(size.width, size.height, event.calculateZoom(),
                                    pan.x, pan.y, center.x, center.y)
                            }
                        } else if (!multi) {
                            val touch = event.changes.first()
                            val end = touch.position
                            if ((end - start).getDistance() > viewConfiguration.touchSlop) moved = true
                            if (moved && drawBox) {
                                val rect = Region(px(minOf(start.x,end.x)), py(minOf(start.y,end.y)),
                                    px(maxOf(start.x,end.x)), py(maxOf(start.y,end.y)))
                                select(rect.takeIf { it.left < it.right && it.top < it.bottom })
                            } else if (moved && touch.positionChanged()) {
                                val shift = end - touch.previousPosition
                                viewport = viewport.adjust(size.width, size.height, 1f, shift.x, shift.y)
                            } else if (!moved && !touch.pressed) {
                                val tx = px(end.x).coerceAtMost(width - 1)
                                val ty = py(end.y).coerceAtMost(height - 1)
                                if (tool == FrameTool.POINT) point(tx, ty)
                                else if (tool == FrameTool.WORDS) candidates.filter { it.box.contains(tx, ty) }
                                    .minByOrNull { it.box.width() * it.box.height() }?.let(tap)
                            }
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                scaleX = viewport.scale
                scaleY = viewport.scale
                translationX = viewport.dx
                translationY = viewport.dy
            }) {
                Image(bitmap.asImageBitmap(), "测试画面", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                Canvas(Modifier.fillMaxSize()) {
                    val sx = size.width / width
                    val sy = size.height / height
                    fun outline(area: Region, color: Color) {
                        val offset = Offset(area.left * sx, area.top * sy)
                        val extent = Size((area.right - area.left) * sx, (area.bottom - area.top) * sy)
                        drawRect(color.copy(alpha = .16f), offset, extent)
                        drawRect(color, offset, extent, style = Stroke(1.8.dp.toPx() / viewport.scale))
                    }
                    labels.forEach { line -> with(line.box) { outline(Region(left, top, right, bottom), Color.Cyan) } }
                    box?.let { outline(it, Color(0xff7bffc6)) }
                    if (x != null && y != null) {
                        val center = Offset(x * sx, y * sy)
                        val factor = 1f / viewport.scale
                        drawCircle(Color.Black, 7.dp.toPx() * factor, center, style = Stroke(3.dp.toPx() * factor))
                        drawCircle(Color.Yellow, 7.dp.toPx() * factor, center, style = Stroke(1.8.dp.toPx() * factor))
                        drawCircle(Color.White, 2.dp.toPx() * factor, center)
                    }
                }
            }
        }
        if (viewport.scale > 1f) {
            FilledTonalButton(onClick = { viewport = FrameViewport() },
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("${(viewport.scale * 100).roundToInt()}% · 复位", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

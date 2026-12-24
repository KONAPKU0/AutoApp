package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.ResultSense
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.recorder.DeltaEvidence
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.OutcomeReview
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay

/** Bytes remain drafts. The step editor commits only the selected references on save. */
internal fun DeltaEvidence.toDraft(): ResultDraft {
    val bytes = if (matchDestination) after else before
    val crop = Replacement("edit-${UUID.randomUUID()}.png",change.box,bytes)
    val rule = RecognitionRule.result(null).withImage(crop,change.box)
    return ResultDraft(null,rule,if (matchDestination) ResultSense.APPEARS else ResultSense.CHANGED)
}

@Composable private fun DeltaCrop(bytes: ByteArray, title: String, modifier: Modifier) {
    val picture = remember(bytes) { checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)).asImageBitmap() }
    Image(picture,title,modifier.height(62.dp))
}

@Composable internal fun DeltaPicker(
    host: AutoApp, script: Script, index: Int, capture: SampleSource?, existing: Int,
    appendable: Boolean, apply: (List<ResultDraft>,Boolean) -> Unit
) {
    var open by remember(script,index,capture) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text("对比前后变化") }
    if (!open) return
    var pair by remember { mutableIntStateOf(0) }
    var review by remember(pair) { mutableStateOf<OutcomeReview?>(null) }
    val selected = remember(pair) { mutableStateListOf<Int>() }
    var append by remember { mutableStateOf(false) }
    val capacity = if (append) 4-existing else 4
    LaunchedEffect(script,index,capture,pair) {
        review = try {
            val witness = if (pair == 0) null else captureForEditor(host,script.game)
            try {
                if (witness != null) delay(400)
                val live = if (witness == null) capture?.load(host,script)
                    else captureForEditor(host,script.game)
                try {
                    withContext(Dispatchers.IO) {
                        OutcomeExtractor(script,host.store,host.vision).changes(index,live,witness)
                    }
                } finally { live?.recycle() }
            } finally { witness?.recycle() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { OutcomeReview("",e.message ?: "请补拍目标画面") }
    }
    FullEditorDialog(close = { open=false }) {
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={open=false}) { Text("取消") }
            Text("对比前后变化",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Button(enabled=selected.size in 1..capacity,onClick={
                val items = requireNotNull(review).changes
                apply(selected.map { items[it].toDraft() },append)
                open=false
            }) { Text(if (selected.isEmpty()) "采用" else "采用 ${selected.size} 项") }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if (host.game == script.game) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    TextButton(enabled=pair>0 && review!=null,onClick={pair=0}) { Text("录制画面") }
                    OutlinedButton(enabled=review!=null,onClick={pair++}) { Text("现场连拍两帧") }
                }
            }
            if (pair>0) Text("对照操作前与现场。只保存选中的局部模板，不替换录制原图。",
                style=MaterialTheme.typography.bodySmall)
            Text(review?.reason ?: "正在对照操作前与两张结果画面…")
            if (review == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            val changes = review?.changes.orEmpty()
            if (changes.isNotEmpty()) {
                if (existing in 1..3 && appendable) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(append, onCheckedChange={ append=it })
                        Text("保留原有的 ${existing} 项条件")
                    }
                }
                Text((if (append) "追加" else "替换") + "完成条件，选中多项时必须全部满足。保存步骤前仍可调整。",
                    style=MaterialTheme.typography.bodySmall)
                if (selected.size>capacity) Text("最多还能添加 $capacity 项，请取消部分勾选。",
                    color=MaterialTheme.colorScheme.error)
                changes.forEachIndexed { i, item ->
                    val box = item.change.box
                    val checked = i in selected
                    val selectable = checked || selected.size < capacity
                    val toggle: () -> Unit = { if (checked) selected.remove(i) else selected.add(i) }
                    OutlinedCard(Modifier.fillMaxWidth().clickable(enabled=selectable,onClick=toggle)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(checked, onCheckedChange={ toggle() },enabled=selectable)
                            Text(item.change.title + " · " + item.change.percent + "% 像素变化")
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                            DeltaCrop(item.before,"操作前",Modifier.weight(1f))
                            Text(" → ")
                            DeltaCrop(item.after,"操作后",Modifier.weight(1f))
                        }
                        Text((if (item.matchDestination) "验证右图出现" else "验证左图区域变化") +
                            " · 位置 ${box.left}, ${box.top}", Modifier.padding(12.dp),style=MaterialTheme.typography.bodySmall)
                    }
                }
                Text("区域变化只说明原位置发生变化。请排除背景、倒计时和过场，优先搭配目标页标志。",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

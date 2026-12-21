package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import kotlinx.coroutines.CancellationException

@Composable
internal fun ReidentifyButton(
    host: AutoApp, script: Script, index: Int, target: RecognitionRule,
    initiallyOpen: Boolean = false, onSelect: (RecognitionRule) -> Unit,
) {
    var open by remember(script.id, index) { mutableStateOf(initiallyOpen) }
    OutlinedButton({ open = true }) { Text("重新识别此步") }
    if (!open) return
    val recorded = remember(script, index) { targetSource(script, index) }
    var source by remember { mutableStateOf(recorded) }
    var frame by remember(source) { mutableStateOf<Bitmap?>(null) }
    var issue by remember(source) { mutableStateOf("") }
    var comparison by remember(source) { mutableStateOf<TargetComparison?>(null) }
    var selected by remember(source) { mutableIntStateOf(0) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) source = SampleSource("本机截图", uri = uri)
    }
    LaunchedEffect(source) {
        val input = source ?: return@LaunchedEffect
        try {
            val bitmap = input.load(host, script)
            frame = bitmap
            comparison = compareTargets(host, script, index, target, bitmap)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "识别失败，请换一张截图" }
    }
    val result = comparison
    val bitmap = frame
    val candidate = result?.options?.getOrNull(selected)
    FullEditorDialog({ open = false }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ open = false }) { Text("返回") }
            Text("重新识别此步", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Button(enabled = candidate != null, onClick = {
                candidate?.let { onSelect(it.rule); open = false }
            }) { Text("采用候选") }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recorded != null) FilterChip(source == recorded, { source = recorded }, { Text(recorded.title) })
                FilterChip(source?.uri != null, { choose.launch("image/*") }, { Text("本机截图") })
            }
            Text("在同一张截图上试识别，不点击。采用后可继续调整，保存步骤后才生效。",
                style = MaterialTheme.typography.bodySmall)
            when {
                source == null -> Text("没有对应的录制画面，请选择同分辨率的完整游戏截图。")
                issue.isNotBlank() -> Text(issue, color = MaterialTheme.colorScheme.error)
                result == null || bitmap == null -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("正在核对原规则、局部增强文字和图片模板…")
                }
                else -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ComparisonCard("当前", bitmap, target, result.original)
                        if (candidate != null) ComparisonCard("候选", bitmap, candidate.rule, candidate.test)
                    }
                    if (candidate == null) Text("没有可靠候选。可换一张截图，或返回后手动选字、框选图片。")
                    else {
                        candidate.rule.maskReport?.let { MaskScores(it) }
                        Text("仅展示在本图命中的候选。双指缩放可核对位置。", style = MaterialTheme.typography.bodySmall)
                        result.options.forEachIndexed { i, option ->
                            Row(Modifier.fillMaxWidth().clickable { selected = i }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(i == selected, null)
                                Text(option.title, Modifier.weight(1f).padding(start = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.ComparisonCard(title: String, frame: Bitmap, rule: RecognitionRule, test: FrameInspection) {
    OutlinedCard(Modifier.weight(1f)) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$title · ${rule.mode.title}", style = MaterialTheme.typography.titleSmall)
            Box(Modifier.fillMaxWidth().height(130.dp)) {
                FrameSurface(frame, FrameTool.TEST, emptyList(), test.box, test.x, test.y, {}, {}, { _, _ -> })
            }
            if (rule.activeText.isNotBlank()) Text("「${rule.activeText}」",
                style = MaterialTheme.typography.bodySmall)
            Text(test.summary, style = MaterialTheme.typography.bodySmall,
                color = if (test.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            if (test.x != null && test.y != null) Text("触点 (${test.x}, ${test.y})",
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

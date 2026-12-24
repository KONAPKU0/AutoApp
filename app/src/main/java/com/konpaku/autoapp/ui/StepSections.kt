package com.konpaku.autoapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.RepairReason
import kotlin.math.roundToInt

internal enum class StepSection(val title: String) {
    RECOGNITION("如何识别"), RESULT("怎样算成功"), FAILURE("失败怎么办"), DELAY("执行前等待多久")
}

internal fun RecognitionRule.advancedSummary(): String = buildList {
    if (mode == MatchMode.ORIGINAL) return@buildList
    if (enhance.filtersActive) add("图像增强")
    if (mode.pixels) {
        if (enhance.mask.isNotBlank()) add(if (enhance.weighted) "加权蒙版" else "蒙版")
        if (enhance.edges || enhance.iconGray || enhance.iconContrast) add("图标增强")
        if (enhance.method != PictureMethod.TEMPLATE) add(enhance.method.title)
        enhance.fallback?.let { add("备用${it.title}") }
        if (mode == MatchMode.IMAGE) group?.let {
            if (it.anchor != null) add("文字锚点")
            if (it.extra.isNotEmpty()) add("多模板")
            if (it.negative.isNotEmpty()) add("反例")
        }
    }
}.joinToString(" · ")

internal fun RecognitionRule.recognitionSummary() = buildList {
    add(mode.title)
    if (mode.words && activeText.isNotBlank()) add("「${activeText.take(15)}」")
    if (mode.pixels && activeImage.isNotBlank()) add("${(threshold*100).roundToInt()}%")
    if (mode != MatchMode.ORIGINAL) add(if (region == null) "全屏" else "局部")
    advancedSummary().takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString(" · ")

internal fun RepairReason.nextAction() = when (this) {
    RepairReason.INTERRUPTED -> "对照现场与录制图"
    RepairReason.BLOCKED -> "修正步骤配置"
    RepairReason.MISSED -> "看图重新选字或框图"
    RepairReason.SHIFTED -> "检查触点与搜索范围"
    RepairReason.UNSTABLE -> "对比同页截图和蒙版"
    RepairReason.LOST_JUMP -> "重新选择跳转步骤"
    RepairReason.RESULT -> "从操作后画面选完成标志"
    RepairReason.DEFERRED -> "处理录制时的提示"
    RepairReason.INCOMPLETE -> "补拍或查看下一步目标"
}

@Composable
internal fun SectionToggle(
    title: String, summary: String, open: Boolean, issue: String? = null,
    change: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium,
        color = when {
            issue != null -> colors.errorContainer
            open -> colors.secondaryContainer
            else -> colors.surfaceContainer
        }) {
        Row(Modifier.fillMaxWidth().semantics { stateDescription = if (open) "已展开" else "已收起" }
            .clickable(role = Role.Button, onClick = change)
            .padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title,style = MaterialTheme.typography.titleSmall)
                Text(issue ?: summary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(6.dp))
            Text(if (open) "收起" else "展开", style = MaterialTheme.typography.labelMedium)
        }
    }
}

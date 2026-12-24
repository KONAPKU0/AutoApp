package com.konpaku.autoapp.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*

internal fun Step.asMarker() = Outcome(
    text = text.takeIf { kind == Kind.WAIT_TEXT || kind == Kind.TAP_TEXT }.orEmpty(),
    image = image, region = listSearch?.area ?: region, threshold = threshold, enhance = enhance, imageGroup = imageGroup)

internal data class ResultDraft(val original: Outcome?,
    val rule: RecognitionRule = RecognitionRule.result(original),
    val sense: ResultSense = original?.sense ?: ResultSense.APPEARS) {
    val valid get() = rule.error(true) == null && (sense != ResultSense.CHANGED ||
        (rule.mode == MatchMode.IMAGE && rule.imageBox != null)) &&
        (sense == ResultSense.APPEARS || build() != null)

    fun build(): Outcome? {
        val source = original?.takeIf { it.image == rule.activeImage && it.text == rule.activeText }
        return rule.applyResult(source)?.copy(sense = sense, more = emptyList(), all = false,
            changeBox = rule.imageBox.takeIf { sense == ResultSense.CHANGED })
    }
}

@Composable internal fun SenseChips(value: ResultSense, change: (ResultSense)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ResultSense.entries.forEach { option ->
            FilterChip(value == option, { change(option) }, { Text(option.label) })
        }
    }
    if (value != ResultSense.APPEARS) Text(if (value == ResultSense.CHANGED)
        "选图片并切到操作前画面，框住会变色的区域。相似度 90% 表示至少 10% 的像素明显变化。"
        else "从操作前画面选字或框图，消失后算完成。",style=MaterialTheme.typography.bodySmall)
}

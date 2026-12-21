package com.konpaku.autoapp.ai

import com.konpaku.autoapp.engine.LoopIntent
import com.konpaku.autoapp.engine.RecordedSeries
import com.konpaku.autoapp.engine.loopWord
import kotlinx.serialization.json.*
import kotlin.math.abs

internal fun loopPayload(series: RecordedSeries, options: AssistOptions): JsonElement = buildJsonObject {
    require(options.cloud && options.words && options.matching)
    val rounds = series.body.chunked(series.width)
    val pattern = rounds.first().mapIndexed { index, step ->
        val moves = rounds.any { abs(it[index].x - step.x) > 24 || abs(it[index].y - step.y) > 24 }
        requireNotNull(step.loopWord()) + if (moves) "(换位置)" else "(同位置)"
    }
    put("model", "deepseek-flash")
    put("thinking", buildJsonObject { put("type", "disabled") })
    put("response_format", buildJsonObject { put("type", "json_object") })
    put("max_tokens", 64)
    put("messages", buildJsonArray {
        add(buildJsonObject {
            put("role", "system")
            put("content", """只对游戏录制模式分类。只输出 JSON，例如 {"intent":"CLAIM"}。
                CLAIM 表示领取并关闭，NAVIGATE 表示切换菜单再返回，RISK 表示可能误操作或敏感消费。
                位置、操作不足以判断或疑似补点则用 UNKNOWN。禁止输出步骤、次数、代码和其他字段。""".trimIndent())
        })
        add(buildJsonObject {
            put("role", "user")
            put("content", "共 ${series.rounds} 轮，操作模式 " + pattern.joinToString(" → "))
        })
    })
}

internal fun parseLoopIntent(content: String): LoopIntent {
    require(content.length <= 100)
    val obj = Json.parseToJsonElement(content).jsonObject
    require(obj.keys == setOf("intent"))
    val intent = obj.getValue("intent").jsonPrimitive
    require(intent.isString)
    return LoopIntent.valueOf(intent.content)
}

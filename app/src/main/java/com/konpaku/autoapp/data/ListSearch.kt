package com.konpaku.autoapp.data

import kotlinx.serialization.Serializable

@Serializable
enum class ListDirection(val label: String) {
    UP("向上"), DOWN("向下"), LEFT("向左"), RIGHT("向右")
}

@Serializable
enum class ListAction(val label: String) {
    TARGET("目标本身"), ROW("同一行按钮"), OFFSET("相对目标中心")
}

/** The rectangle covers both the item column and any associated control. */
@Serializable
data class ListSearch(
    val area: Region,
    val direction: ListDirection = ListDirection.UP,
    val limit: Int = 5,
    val action: ListAction = ListAction.TARGET,
    val button: String = "",
    val tolerance: Int = 28,
    val dx: Int = 0,
    val dy: Int = 0,
) {
    fun error(game: Game, step: Step): String? = when {
        step.kind != Kind.TAP_TEXT && step.kind != Kind.TAP_IMAGE -> "请先设置文字或图片点击目标"
        area.left !in 0 until game.width || area.top !in 0 until game.height ||
            area.right !in 1..game.width || area.bottom !in 1..game.height ||
            area.right - area.left < 64 || area.bottom - area.top < 64 -> "请框选不小于 64 × 64 的列表范围"
        step.templateBox?.let { it.right-it.left > area.right-area.left ||
            it.bottom-it.top > area.bottom-area.top } == true -> "列表范围小于模板"
        limit !in 0..30 -> "最大滑动次数为 0 到 30"
        tolerance !in 1..240 -> "行高容差为 1 到 240 像素"
        button.length > 80 || action == ListAction.ROW && button.split('|').any(String::isBlank) ->
            "请填写同一行的按钮文字"
        dx !in -game.width..game.width || dy !in -game.height..game.height -> "相对位置超出画面尺寸"
        else -> null
    }
}

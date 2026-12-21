package com.konpaku.autoapp.data

import java.util.UUID
import java.text.Normalizer
import kotlinx.serialization.Serializable

@Serializable
enum class FailureMode(val title: String) {
    PAUSE("暂停，等我处理"), RETRY("重新等待当前目标"), HOME_RETRY("回到主页后重跑本轮"),
    HOME_SKIP("回到主页后跳过此脚本"), RESTART("重启游戏并重跑本轮"), STOP("结束执行")
}

@Serializable
data class Recovery(val mode: FailureMode = FailureMode.PAUSE, val limit: Int = 1,
                    val returnHome: Boolean = false, val keepFailure: Boolean = true,
                    val maxMinutes: Int = 0)

@Serializable
enum class PopupKind(val label: String) {
    NOTICE("公告"), EVENT("活动"), NETWORK("网络"), REWARD("奖励提示"), MANUAL("人工处理")
}

@Serializable
data class PopupRule(
    val title: String,
    val scriptId: String,
    val enabled: Boolean = true,
    val kind: PopupKind = PopupKind.NOTICE,
    val limit: Int = 1,
    val stepsDigest: String = "",
    // A learned helper must not race the original demonstration on its own route.
    val learnedFrom: String = "",
) {
    internal val key get() = Normalizer.normalize(title, Normalizer.Form.NFKC).filterNot { it.isWhitespace() }.lowercase()
}

@Serializable
data class GameAssist(
    val anchors: List<Outcome> = emptyList(),
    val returnId: String = "",
    val popups: List<PopupRule> = emptyList(),
    val betweenParts: Boolean = false,
    val pages: List<SavedPage> = emptyList(),
) {
    val ready get() = anchors.size >= 2
    fun validate() {
        require(pages.size <= 40 && pages.distinctBy { it.name }.size == pages.size) {
            "每个游戏规格最多可保存 40 个不同名称的页面"
        }
        require(anchors.size <= 6 && (!betweenParts || ready)) { "请先在游戏预览中设置主页" }
        require(popups.size <= 32) { "每个游戏配置最多保留 32 条弹窗规则" }
        require(popups.all { it.title.trim().length in 2..40 && '|' !in it.key && it.key.isNotBlank() } &&
            popups.distinctBy { it.key }.size == popups.size) { "请输入不同的完整弹窗标题（2 至 40 字）" }
        popups.forEach {
            if (it.learnedFrom.isNotEmpty()) require(it.kind == PopupKind.NOTICE && it.stepsDigest.isNotBlank() &&
                it.learnedFrom.matches(Regex("[a-zA-Z0-9_-]{1,120}")) && it.learnedFrom != it.scriptId)
            require(if (it.kind == PopupKind.MANUAL) it.scriptId.isEmpty() else it.scriptId.isNotBlank()) { "请检查响应脚本" }
            require(it.limit == 1 || it.kind == PopupKind.NETWORK && it.limit in 2..3) { "仅网络弹窗可重试，最多 3 次" }
            require(it.stepsDigest.isEmpty() || it.stepsDigest.matches(Regex("[0-9a-f]{64}"))) { "响应脚本校验信息无效" }
        }
    }
}

internal fun profileAssets(game: Game): Script {
    val key = listOf(game.pkg, game.width, game.height, game.dpi).joinToString(":")
    return Script(game, "主页标志", emptyList(), "profile-" + UUID.nameUUIDFromBytes(key.toByteArray()))
}

package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.normalized
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A deliberately narrow instruction set. AI cannot provide a script or substitute recognition data. */
@Serializable
private data class Reply(val suggestions: List<Suggestion>)

@Serializable
private data class Suggestion(
    val id: Int,
    val name: String,
    val mode: String = "keep",
    val timeoutMs: Long? = null,
    val vetoRetry: Boolean = false,
)

internal object Suggestions {
    // Nothing derived from free-form OCR (names, chats, transaction IDs) leaves the device.
    // Keep the spelling of actual UI labels in the script itself.
    private val knownButtons = """
        任务 任務 每日任务 每日任務 日常 日常任务 日常任務 每日 每周 每週 周常 週常
        成就 活跃度 活躍度 活动 活動 邮件 郵件 信箱 背包 奖励 獎勵 福利
        活动任务 活動任務 活动奖励 活動獎勵 点击开始 點擊開始 进入游戏 進入遊戲
        点击空白处关闭 點擊空白處關閉 获得道具 獲得道具
        领 领取 領取 一键领取 一鍵領取 全部领取 全部領取 一括领取 領取全部 领取全部 領取獎勵 领取奖励
        完成 领取成功 領取成功 已领取 已領取 已完成 返回 主页 主頁 首页 首頁 确认 確認 确定 確定
        下一步 繼續 继续 取消 關閉 关闭 进入 進入 开始 開始 开始游戏 開始遊戲
        ミッション デイリー デイリーミッション 報酬 一括受取 一括受け取り 受取 受け取る
        ホーム プレゼント メール 戻る 次へ 確認 閉じる キャンセル ゲームスタート
        イベント イベント報酬 イベントミッション
        OK tasks missions daily dailies dailymissions dailytasks rewards claim collect claimall collectall claimrewards
        event events eventrewards eventmissions
        inbox mail home back close confirm accept continue cancel start next completed
    """.trim().split(Regex("\\s+")).map(::normalized).toSet()
    private val privateScreen = Regex(
        "登入|登錄|登录|登陆|綁定帳|绑定账|密碼|密码|驗證|验证|支付|付款|儲值|充值|二維碼|二维码|" +
        "购买|購買|付费|付費|課金|購入|チャージ|ログイン|パスワード|決済|認証|" +
        "purchase|^pay|^buy|captcha|signin|login|password|verification|checkout|authenticate"
    )

    fun privateScreen(text: List<String>): Boolean =
        Safety.screenWarning(text) || text.any { privateScreen.containsMatchIn(normalized(it)) }

    fun label(text: String): String = normalized(text).takeIf { it in knownButtons }.orEmpty()

    /** Page evidence stays local. Share only a known label, never a free-form name or image path. */
    fun context(script: Script, index: Int): String {
        val step = script.steps[index]
        if (!step.verifyResult) return ""
        val expected = label(step.outcome?.text.orEmpty())
        val next = script.steps.getOrNull(index + 1)?.takeIf {
            !step.breakAfter && it.delayMs > 0 && it.before.isNotBlank() &&
                (it.kind == Kind.TAP_TEXT || it.kind == Kind.TAP_IMAGE)
        }?.let { label(it.text) }.orEmpty()
        return buildString {
            if (expected.isNotEmpty()) append(" expectedLabel=$expected")
            if (next.isNotEmpty()) append(" nextLabel=$next")
        }
    }

    private val validName = Regex("[一-鿿]{2,16}")

    fun apply(script: Script, ids: Set<Int>, json: String): Script {
        val items = try {
            Json.decodeFromString<Reply>(json).suggestions
        } catch (_: Exception) {
            error("AI 返回格式无效")
        }
        require(items.isNotEmpty() && items.size <= ids.size && items.distinctBy { it.id }.size == items.size)
        val result = script.steps.toMutableList()
        for (item in items) {
            require(item.id in ids && item.id in result.indices)
            val step = result[item.id]
            require(step.kind == Kind.TAP_TEXT || step.kind == Kind.TAP_IMAGE)
            val kind = when (item.mode) {
                "keep" -> step.kind
                "text" -> {
                    require(label(step.text).isNotEmpty())
                    Kind.TAP_TEXT
                }
                "image" -> {
                    require(step.image.isNotBlank())
                    Kind.TAP_IMAGE
                }
                else -> error("AI 建议包含未允许的操作")
            }
            val name = item.name.trim()
            require(validName.matches(name) && !Safety.blocked(name))
            val timeoutMs = item.timeoutMs?.let {
                require(it in 5_000..180_000)
                maxOf(it, step.timeoutMs)
            } ?: step.timeoutMs
            result[item.id] = step.copy(
                name = name, kind = kind, timeoutMs = timeoutMs,
                allowRetry = step.allowRetry && !item.vetoRetry,
            )
        }
        return script.copy(steps = result)
    }
}

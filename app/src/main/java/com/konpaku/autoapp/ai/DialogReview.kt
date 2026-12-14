package com.konpaku.autoapp.ai

import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.normalized

/** A coarse label, never a prompt, title, OCR line or action supplied by a model. */
internal enum class DialogReview(val hint: Advice) {
    UNKNOWN(Advice.DIALOG), NETWORK(Advice.CONNECTION), ANNOUNCEMENT(Advice.NOTICE),
    REWARD(Advice.RESULT), CHOICE(Advice.DIALOG), PROTECTED(Advice.MANUAL);

    companion object {
        private val network = Regex("通信エラー|再接続|再試行|接続に失敗|网络异常|網絡異常|網路異常|连接失败|連接失敗|重试|重試|retry|connectionlost|networkerror")
        private val notice = Regex("公告|お知らせ|イベント情報|announcement|eventnotice")
        private val reward = Regex("获得道具|獲得道具|领取成功|領取成功|已领取|已領取|報酬獲得|受け取りました|rewardsreceived|alreadyclaimed")
        fun detect(words: List<String>, prompt: Boolean): DialogReview? {
            if (Suggestions.privateScreen(words)) return PROTECTED
            val labels = words.map(::normalized)
            val choice = words.any(Safety::approval)
            val networkIssue = labels.any(network::containsMatchIn)
            if (!prompt && !choice && !networkIssue) return null
            val matches = listOfNotNull(
                NETWORK.takeIf { networkIssue },
                ANNOUNCEMENT.takeIf { labels.any(notice::containsMatchIn) },
                REWARD.takeIf { labels.any(reward::containsMatchIn) }
            )
            return when {
                words.any(Safety::blocked) -> PROTECTED
                matches.size > 1 -> UNKNOWN
                matches.size == 1 -> matches.single()
                choice -> CHOICE
                else -> UNKNOWN
            }
        }
    }
}

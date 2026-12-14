package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay

/** Sample current pixels, never the incident screenshot. No popup helper or gesture is run. */
internal suspend fun ResumePoint.verifyLive(
    script: Script, remote: IGameDevice, store: Store, vision: Vision
) {
    val matcher = FrameMatcher(script,store,vision)
    val rules = store.assist(script.game).popups
    repeat(2) { sample ->
        if (sample > 0) delay(350)
        check(remote.valid(script.game.pkg)) { "游戏窗口已变化" }
        val bytes = remote.frame()
        check(bytes != null && bytes.isNotEmpty()) { "无法检查当前画面，请先人工处理" }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "无法读取画面" }
        try {
            val labels = matcher.read(bitmap)
            val words = labels.map { it.text }
            check(!Suggestions.privateScreen(words) && words.none(Safety::approval) &&
                words.none(::isLoadingLabel) && selectPopup(rules,labels.map { it.text to it.score }) == null) {
                "仍在加载或有弹窗，请先在游戏内处理"
            }
            check(marker.text.isBlank() || labels.count { matchesText(it.text,marker.text) } <= 1) {
                "有多个同名标志，请手动核对画面"
            }
            check(matcher.arrived(marker,bitmap,labels)) { "未匹配第 ${index+1} 步的标志，未继续执行" }
        } finally { bitmap.recycle() }
    }
    check(remote.valid(script.game.pkg)) { "游戏窗口已变化" }
}

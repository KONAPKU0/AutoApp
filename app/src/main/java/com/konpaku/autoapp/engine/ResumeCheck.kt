package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.FrameStamp
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.device.sample
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay

/** One instance per read-only verification. A stalled producer can be polled by recovery,
 * but a display replacement invalidates the entire check. The caller owns the decoded frame. */
internal class LiveCheckFrames(private val game: Game, private val remote: IGameDevice) {
    private var previous: FrameStamp? = null

    fun next(): Bitmap {
        if (!remote.valid(game.pkg)) throw ScenePending("游戏已离开虚拟屏")
        val sample = remote.sample() ?: throw ScenePending("无法读取虚拟屏")
        val bytes = sample.bytes
        if (sample.localOnly || bytes.isEmpty()) throw ManualScreen()
        if (!sample.stamp.follows(previous)) {
            check(sample.stamp.session == previous?.session) { "复核期间虚拟屏已重建，请重新核对" }
            throw ScenePending("尚未取得第二张独立画面，请稍后重试")
        }
        previous = sample.stamp
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "无法读取当前画面" }
    }
}

/** Sample current pixels, never the incident screenshot. No popup helper or gesture is run. */
internal suspend fun ResumePoint.verifyLive(
    script: Script, remote: IGameDevice, store: Store, vision: Vision
) {
    val matcher = FrameMatcher(script,store,vision)
    val rules = store.assist(script.game).popups
    val frames = LiveCheckFrames(script.game, remote)
    repeat(2) { pass ->
        if (pass > 0) delay(350)
        val bitmap = frames.next()
        try {
            val labels = matcher.read(bitmap)
            val words = labels.map { it.text }
            check(!Suggestions.privateScreen(words) && words.none(Safety::approval) &&
                words.none(::isLoadingLabel) && selectPopup(rules,popupWords(labels)) == null) {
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

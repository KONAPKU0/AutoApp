package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.delay

internal fun homeVotes(total: Int, found: Int) = total in 2..6 && found >= maxOf(2, (total * 2 + 2) / 3)

internal val consequential = Regex("领取|領取|受取|受け取|兑换|兌換|抽取|交換|claim|collect|redeem", RegexOption.IGNORE_CASE)

internal fun Script.canAssist() = steps.size in 1..12 && steps.any { it.enabled && it.kind.isTap() } && steps.all {
    when (it.kind) {
        Kind.WAIT_IMAGE, Kind.WAIT_TEXT -> true
        Kind.TAP_IMAGE, Kind.TAP_TEXT -> it.before.isNotEmpty() && it.region != null &&
            !Safety.blocked(it.text) && !Safety.blocked(it.name) && !Safety.approval(it.text) &&
            !consequential.containsMatchIn(it.text + it.name) && (it.text.isNotBlank() || it.image.isNotBlank())
        else -> false
    }
}

internal class HomeGuard(private val game: Game, val store: Store, val vision: Vision) {
    private val assets = profileAssets(game)
    private val matcher = FrameMatcher(assets, store, vision)
    private fun capture(device: IGameDevice): Bitmap {
        check(device.valid(game.pkg)) { "游戏不在目标虚拟屏" }
        val bytes = device.frame()?.takeIf { it.isNotEmpty() } ?: error("请在已登录的游戏主页操作")
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("无法读取游戏画面")
    }

    suspend fun learn(device: IGameDevice): GameAssist {
        val before = capture(device)
        try {
            val old = matcher.read(before)
            check(old.none { isLoadingLabel(it.text) || Safety.approval(it.text) }) { "请等待加载完成并关闭弹窗" }
            delay(520)
            val live = capture(device)
            try {
                val current = matcher.read(live)
                check(current.none { isLoadingLabel(it.text) || Safety.approval(it.text) }) { "请先关闭弹窗" }
                val anchors = mutableListOf<Outcome>()
                val cells = mutableSetOf<Pair<Int,Int>>()
                val id = UUID.randomUUID().toString()
                for (line in current.sortedByDescending { it.score }) {
                    val b = line.box
                    val text = normalized(line.text)
                    if (line.score < .82f || text.length !in 2..14 || !text.all(Char::isLetter)
                        || Safety.blocked(text) || b.centerY() < game.height / 9 ||
                        current.count { normalized(it.text) == text } != 1 ||
                        old.none { normalized(it.text) == text && Rect.intersects(it.box,b) }) continue
                    val cell = (b.centerX()*6/game.width) to (b.centerY()*4/game.height)
                    if (cell in cells) continue
                    val region = Rect(b).apply { inset(-18,-16); intersect(0,0,game.width,game.height) }
                    val tile = Bitmap.createBitmap(live,b.left,b.top,b.width(),b.height())
                    try {
                        if ((vision.match(before,tile,region)?.score ?: 0f) < .82f) continue
                        val image = "home-$id-${anchors.size}.png"
                        val bytes = ByteArrayOutputStream()
                        check(tile.compress(Bitmap.CompressFormat.PNG,100,bytes))
                        store.snapshot(assets,image,bytes.toByteArray())
                        anchors += Outcome(line.text,image,Region(region.left,region.top,region.right,region.bottom),.8f)
                        cells += cell
                    } finally { if (tile !== live) tile.recycle() }
                    if (anchors.size == 6) break
                }
                check(anchors.size >= 2) { "未找到两处稳定的文字标志，请在主页等动画结束后再试" }
                val prior = store.assist(game)
                val cfg = prior.copy(anchors = anchors)
                store.saveAssist(game,cfg)
                prior.anchors.filter { it.image.startsWith("home-") }.forEach { store.file(assets,it.image).delete() }
                return cfg
            } finally { live.recycle() }
        } finally { before.recycle() }
    }

    fun visible(cfg: GameAssist, screen: Bitmap, lines: List<Label>): Boolean {
        if (!cfg.ready || lines.any { Safety.approval(it.text) || isLoadingLabel(it.text) } ||
            cfg.popups.any { rule -> rule.enabled && lines.any { matchesText(it.text,rule.title) } }) return false
        // Require a visual match as well as text/location to reject dimmed or obscured menus.
        return homeVotes(cfg.anchors.size, cfg.anchors.count {
            matcher.arrived(it.copy(text = ""),screen,lines) &&
                matcher.arrived(it.copy(image = ""),screen,lines)
        })
    }
}

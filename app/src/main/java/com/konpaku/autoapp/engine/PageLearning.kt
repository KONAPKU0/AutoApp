package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.delay
import kotlin.math.abs

internal data class PageSample(val page: SavedPage, val png: ByteArray)

internal fun safeLearningScreen(lines: List<Label>): Boolean {
    val words = lines.map { it.text }
    return !Suggestions.privateScreen(words) && !Safety.screenWarning(words) &&
        words.none { isLoadingLabel(it) || Safety.approval(it) || Safety.blocked(it) }
}

internal fun Bitmap.cropPng(box: Region): ByteArray {
    val tile = Bitmap.createBitmap(this,box.left,box.top,box.right-box.left,box.bottom-box.top)
    return try {
        ByteArrayOutputStream().use {
            check(tile.compress(Bitmap.CompressFormat.PNG,100,it))
            it.toByteArray()
        }
    } finally { if (tile !== this) tile.recycle() }
}

/** Build and test a positioned image and a different text landmark against two independent frames. */
internal fun pageSample(
    game: Game, name: String, store: Store, vision: Vision,
    first: Bitmap, old: List<Label>, live: Bitmap, lines: List<Label>,
): PageSample? {
    if (listOf(first, live).any { it.width != game.width || it.height != game.height } ||
        !safeLearningScreen(old) || !safeLearningScreen(lines)) return null
    val stable = lines.filter { label ->
        val text = normalized(label.text)
        val box = label.box
        label.score >= .86f && text.length in 2..20 && text.all(Char::isLetter) &&
            label.text.length <= 20 && !consequential.containsMatchIn(text) &&
            !matchesText(text,"返回|取消|关闭|關閉|閉じる|戻る|Close|Cancel|Back") &&
            lines.count { normalized(it.text) == text } == 1 &&
            old.singleOrNull { normalized(it.text) == text }?.let {
                it.score >= .86f && abs(it.box.centerX()-box.centerX()) <= 6 && abs(it.box.centerY()-box.centerY()) <= 6
            } == true && box.width() in 12..480 && box.height() in 8..128 &&
            Rect(0,0,game.width,game.height).contains(box)
    }.sortedBy { it.box.top }.take(20)
    val image = "page-${UUID.randomUUID()}.png"
    val assets = profileAssets(game)
    for (target in stable.take(6)) {
        val b = target.box
        fun distance(other: Label) = maxOf(abs(other.box.centerX()-b.centerX()), abs(other.box.centerY()-b.centerY()))
        val anchor = stable.filter { distance(it) in 40..400 && !Rect.intersects(it.box,b) }
            .maxByOrNull(::distance) ?: continue
        val page = SavedPage(name,image,target.text,Region(b.left,b.top,b.right,b.bottom),
            WordAnchor(anchor.text,anchor.box.centerX()-b.centerX(),anchor.box.centerY()-b.centerY()))
        val png = live.cropPng(page.box)
        val matcher = FrameMatcher(assets,store,vision,drafts=mapOf(image to png))
        val wait = page.waitFor(game)
        fun confirmed(bitmap: Bitmap, labels: List<Label>): Boolean {
            if (matcher.find(wait,bitmap,labels)?.positive != true) return false
            val found = matcher.evidence?.box ?: return false
            return abs(found.left-b.left) <= 6 && abs(found.top-b.top) <= 6
        }
        if (confirmed(first,old) && confirmed(live,lines)) return PageSample(page,png)
    }
    return null
}

internal suspend fun learnPage(game: Game, name: String, store: Store, vision: Vision, device: IGameDevice): SavedPage {
    fun grab(): Bitmap {
        check(device.valid(game.pkg)) { "游戏窗口已改变" }
        val bytes = requireNotNull(device.frame()) { "无法截取画面" }
        return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "无法读取页面" }
    }
    val assets = profileAssets(game)
    val matcher = FrameMatcher(assets,store,vision)
    val first = grab()
    try {
        val old = matcher.read(first)
        delay(550)
        val live = grab()
        try {
            val current = matcher.read(live)
            val config = store.assist(game)
            check(selectPopup(config.popups,popupWords(current)) == null) { "请先关闭弹窗" }
            val sample = requireNotNull(pageSample(game,name,store,vision,first,old,live,current)) {
                "没有找到两处稳定且不同的文字标志，请关闭弹窗并等页面加载完毕"
            }
            sample.page.checkPage(game)
            check(device.valid(game.pkg)) { "游戏窗口已改变" }
            synchronized(store) {
                val latest = store.assist(game)
                val updated = latest.copy(pages = latest.pages + sample.page)
                updated.validate()
                store.snapshot(assets,sample.page.image,sample.png)
                store.saveAssist(game,updated)
            }
            return sample.page
        } finally { live.recycle() }
    } finally { first.recycle() }
}

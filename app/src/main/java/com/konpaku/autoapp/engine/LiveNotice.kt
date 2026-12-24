package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.util.UUID
import kotlin.math.abs

private const val CLOSE_WORDS = "关闭|關閉|閉じる|Close"
private const val CLOSE_SYMBOLS = "×|X"

internal fun closeAreaClear(lines: List<Label>, x: Int, y: Int): Boolean {
    val area = Rect(x-33,y-29,x+33,y+29)
    val near = lines.filter { it.score >= .70f && Rect.intersects(it.box,area) }
    return near.size <= 1 && near.all { matchesText(it.text,CLOSE_WORDS) || matchesText(it.text,CLOSE_SYMBOLS) }
}

/** A symbol must have four contrasting diagonal arms. An empty corner is never a close button. */
internal fun closeCross(pixels: IntArray, width: Int, height: Int): Boolean {
    if (width !in 36..80 || height !in 36..80 || pixels.size != width * height) return false
    fun distance(a: Int,b: Int) = abs((a shr 16 and 255)-(b shr 16 and 255)) +
        abs((a shr 8 and 255)-(b shr 8 and 255)) + abs((a and 255)-(b and 255))
    fun pixel(x: Int,y: Int) = pixels[y*width+x]
    for (y in height/2-6..height/2+6) for (x in width/2-6..width/2+6) {
        val center = pixel(x,y)
        var good = 0
        for (d in 4..11) {
            if (distance(center,pixel(x+d,y)) < 130 || distance(center,pixel(x-d,y)) < 130 ||
                distance(center,pixel(x,y+d)) < 130 || distance(center,pixel(x,y-d)) < 130) continue
            if (distance(center,pixel(x+d,y+d)) < 90 && distance(center,pixel(x+d,y-d)) < 90 &&
                distance(center,pixel(x-d,y+d)) < 90 && distance(center,pixel(x-d,y-d)) < 90) good++
        }
        if (good >= 4) return true
    }
    return false
}

internal fun Script.noticeTap(game: Game): Step {
    val tap = steps.singleOrNull()
    require(this.game == game && tap != null && tap.kind == Kind.TAP && tap.before.isNotBlank() &&
        !tap.breakAfter && tap.enabled && tap.x in 23..game.width-23 && tap.y in 19..game.height-19) {
        "只能示范一次关闭点击，请勿滑动、暂停或点击其他按钮"
    }
    return tap
}

internal class LiveNotice(
    val point: InsertionPoint, val sample: NoticeSample, val closeMark: String,
    val opened: ByteArray, val closed: ByteArray, private val recordingId: String,
) {
    val destination = point.target.text.ifBlank { point.target.name }.take(48)

    fun save(store: Store) = store.saveNotice(point.script,sample,recordingId,mapOf(
        sample.action.before to opened, sample.action.after to closed))
}

/** Only accepts a user tap captured by the recorder. This class has no touch dispatcher. */
internal class LiveNoticeLearning(
    private val point: InsertionPoint, private val store: Store, private val vision: Vision,
) {
    private val script = point.script
    private val game = script.game
    private val matcher = FrameMatcher(script,store,vision)
    private val marker = point.target.asMarker()

    suspend fun inspect(raw: Script, remote: IGameDevice): LiveNotice {
        require(!point.nested && raw.id != script.id && point.target.safeDestination())
        val tap = raw.noticeTap(game)
        val opened = store.file(raw,tap.before).readBytes()
        check(point.target.before.isNotBlank() && store.file(script,point.target.before).isFile) {
            "该步骤缺少原目标画面，无法核对返回位置。未保存规则"
        }
        val prior = store.file(script,point.target.before).readBytes()
        check(remote.valid(game.pkg)) { "游戏已离开虚拟屏" }
        val closed = checkNotNull(remote.frame()?.takeIf { it.isNotEmpty() }) { "无法读取返回画面" }
        val result = decode(opened) { popup ->
            decode(prior) { original ->
                decode(closed) { after ->
                    evaluate(tap,popup,matcher.read(popup),original,matcher.read(original),after,matcher.read(after))
                }
            }
        }
        // Independently read two new frames. No skip or already-finished result may pass.
        verifyNext(script,point.index,remote,store,vision,previous=marker)
        return LiveNotice(point,result.first,result.second,opened,closed,raw.id)
    }

    private inline fun <T> decode(data: ByteArray, block: (Bitmap) -> T): T {
        val frame = checkNotNull(BitmapFactory.decodeByteArray(data,0,data.size)) { "缺少可用的录制画面" }
        return try { block(frame) } finally { frame.recycle() }
    }

    internal fun evaluate(
        tap: Step, popup: Bitmap, lines: List<Label>, original: Bitmap, recorded: List<Label>,
        returned: Bitmap, live: List<Label>,
    ): Pair<NoticeSample,String> {
        val title = checkNotNull(noticeHeading(lines,game)) { "没有唯一的安全公告标题，不能复用" }
        val rules = store.assist(game).popups
        check(selectPopup(rules,popupWords(lines)) == null && rules.none { matchesText(it.title,title.text) }) {
            "该公告已登记，请在「主页与弹窗」中核对"
        }
        val x=tap.x
        val y=tap.y
        val anchor=WordAnchor(title.text,title.box.centerX()-x,title.box.centerY()-y)
        check(maxOf(abs(anchor.dx),abs(anchor.dy)) in 48..400 && closeAreaClear(lines,x,y)) {
            "关闭位置与标题不匹配，或附近有其他按钮"
        }
        val box=Region(x-23,y-19,x+23,y+19)
        val roi=Region(maxOf(0,x-33),maxOf(0,y-29),minOf(game.width,x+33),minOf(game.height,y+29))
        val close = lines.singleOrNull { it.score >= .86f && matchesText(it.text,CLOSE_WORDS) &&
            it.box.contains(x,y) }?.text ?: run {
            val pixels = IntArray(46*38)
            popup.getPixels(pixels,0,46,box.left,box.top,46,38)
            check(x>=game.width*3/5 && y<=game.height*2/5 && closeCross(pixels,46,38)) {
                "请点明确的关闭文字或右上角的叉号，其他操作无法复用"
            }
            "右上角 ×"
        }
        check(!matcher.arrived(marker,popup,lines,beforeTap=true) &&
            restoredAfterOverlay(original,popup,returned,box)) { "没有确认遮层消失并恢复原页面" }
        for ((frame,words) in listOf(original to recorded, returned to live)) {
            check(safeLearningScreen(words) && words.none { matchesText(it.text,title.text) } &&
                selectPopup(rules,popupWords(words)) == null && matcher.arrived(marker,frame,words)) {
                "录制页和返回页未同时命中原目标"
            }
        }
        val id = UUID.randomUUID()
        val image="close-$id.png"
        val crop=popup.cropPng(box)
        val action=Step("关闭「${title.text}」",Kind.TAP_IMAGE,x=x,y=y,image=image,
            region=roi,threshold=.96f,timeoutMs=5000,templateBox=box,before="notice-$id.jpg",
            after="return-$id.jpg",imageGroup=ImageGroup(box,anchor=anchor),outcome=marker,
            manual=true,allowRetry=false)
        val preview=FrameMatcher(script,store,vision,drafts=mapOf(image to crop))
        check(preview.find(action,popup,lines)==Hit(x,y) && preview.matchCount<=1) {
            "关闭图案不唯一，请仅处理这一次"
        }
        return NoticeSample(title.text,action,crop) to close
    }
}

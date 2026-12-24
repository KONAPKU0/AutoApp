package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.resultFrames
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

private val noticeTitle = Regex(
    "公告|活動情報|活动信息|活动通知|活動通知|お知らせ|イベント情報|announcement|eventnotice|^notice$"
)

internal data class NoticeSample(val title: String, val action: Step, val crop: ByteArray)

internal fun noticeHeading(lines: List<Label>, game: Game): Label? {
    if (!safeLearningScreen(lines) || !passiveNotice(lines.map { it.text })) return null
    return lines.singleOrNull { line ->
        val text = normalized(line.text)
        text.length in 2..40 && line.text.length <= 40 && '|' !in text && noticeTitle.containsMatchIn(text)
    }?.takeIf {
        it.score >= .90f && it.box.centerY() in game.height/16..game.height*2/5 &&
            it.box.centerX() in game.width/6..game.width*5/6
    }
}

/** Require independent evidence of a restored backdrop and a dimmed rim around a distinct panel. */
internal fun restoredAfterOverlay(previous: Bitmap, open: Bitmap, closed: Bitmap, excluded: Region): Boolean {
    if (previous.width != open.width || previous.height != open.height ||
        !sameIconPage(previous,closed,excluded)) return false
    fun luminance(rgb: Int) = ((rgb shr 16 and 255)*3 + (rgb shr 8 and 255)*6 + (rgb and 255))/10
    var dimmed = 0
    var changed = 0
    var sides = 0
    for (r in 0 until 12) for (c in 0 until 20) {
        val x = (2*c+1)*open.width/40
        val y = (2*r+1)*open.height/24
        val before = luminance(previous.getPixel(x,y))
        val during = luminance(open.getPixel(x,y))
        val after = luminance(closed.getPixel(x,y))
        if (abs(before-after) > 23) continue
        when {
            c <= 1 || c >= 18 || r == 0 || r == 11 -> if (after-during >= 24) {
                dimmed++
                sides = sides or when { c <= 1 -> 1; c >= 18 -> 2; r == 0 -> 4; else -> 8 }
            }
            c in 4..15 && r in 3..8 && abs(after-during) > 34 -> changed++
        }
    }
    return dimmed >= 18 && sides.countOneBits() >= 2 && changed >= 14
}

/** A suggestion has no side effects. Re-check all evidence at the moment the user accepts it. */
internal class NoticeLearning(private val script: Script, private val store: Store, private val vision: Vision) {
    private val game = script.game
    private val matcher = FrameMatcher(script,store,vision)
    private fun frame(name: String) = BitmapFactory.decodeFile(store.file(script,name).path)

    fun detect(index: Int, heading: String, open: Bitmap, lines: List<Label>): NoticeSample? {
        val step = script.steps[index]
        val previous = script.steps.getOrNull(index-1) ?: return null
        if (!previous.enabled || !previous.kind.isTap() || !OutcomeExtractor.follows(previous,step) ||
            step.kind !in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE) || !step.enabled || step.manual ||
            !step.verifyResult || step.outcome == null || step.reviewHint != null || step.breakAfter ||
            step.onTimeout != TimeoutAction.INHERIT || step.otherwiseText.isNotEmpty() || step.otherwiseImage.isNotEmpty() ||
            step.imageGroup != null || step.enhance.autoMaskDisabled || step.enhance.mask.isNotEmpty() && !step.enhance.weighted ||
            step.x < 0 || step.y < 0 || step.x >= game.width || step.y >= game.height ||
            Safety.blocked(step.name) || Safety.approval(step.name) || consequential.containsMatchIn(step.name)) return null
        val title = noticeHeading(lines,game)?.takeIf { it.text == heading } ?: return null
        val close = "关闭|關閉|閉じる|Close|×|X"
        val explicit = matchesText(step.text,close)
        if (step.text.isNotBlank() && !explicit) return null
        // For a symbol-only target require a demonstrated press in the upper-right of the panel.
        if (!explicit && (step.x < game.width*3/5 || step.y > game.height*2/5)) return null
        val word = WordAnchor(title.text,title.box.centerX()-step.x,title.box.centerY()-step.y)
        if (word.dx !in -400..400 || word.dy !in -400..400 || maxOf(abs(word.dx),abs(word.dy)) < 48) return null
        val box = Region(step.x-23,step.y-19,step.x+23,step.y+19)
        if (box.left < 0 || box.top < 0 || box.right > game.width || box.bottom > game.height) return null
        val roi = Region(maxOf(0,box.left-10),maxOf(0,box.top-10),minOf(game.width,box.right+10),minOf(game.height,box.bottom+10))
        if (lines.any { Rect.intersects(it.box,Rect(roi.left,roi.top,roi.right,roi.bottom)) &&
                it.score >= .70f && !matchesText(it.text,close) }) return null
        val actual = matcher.find(step,open,lines) ?: return null
        if (!actual.positive || actual.approval || abs(actual.x-step.x)>12 || abs(actual.y-step.y)>12) return null
        val result = step.outcome
        if (matcher.arrived(result,open,lines,true)) return null
        val after = resultFrames(script,index).firstOrNull()?.first ?: return null
        val prior = frame(previous.before) ?: return null
        try {
            val destination = frame(after) ?: return null
            try {
                if (!restoredAfterOverlay(prior,open,destination,box)) return null
                for (background in listOf(destination,prior)) {
                    val words = matcher.read(background)
                    if (!safeLearningScreen(words) || words.any { matchesText(it.text,title.text) } ||
                        !matcher.arrived(result,background,words)) return null
                }
                val crop = open.cropPng(box)
                val image = "notice-${UUID.randomUUID()}.png"
                val action = Step("关闭「${title.text}」",Kind.TAP_IMAGE,x=step.x,y=step.y,image=image,
                    region=roi,threshold=.94f,timeoutMs=5000,templateBox=box,before=step.before,after=after,
                    imageGroup=ImageGroup(box,anchor=word),outcome=result,manual=true,allowRetry=false)
                val check = FrameMatcher(script,store,vision,drafts=mapOf(image to crop))
                if (check.find(action,open,lines) != Hit(step.x,step.y)) return null
                return NoticeSample(heading,action,crop)
            } finally { destination.recycle() }
        } finally { prior.recycle() }
    }

    fun suggest(index: Int, open: Bitmap, lines: List<Label>): NoticeSample? {
        if (index == 0) return null
        return try {
            val title = noticeHeading(lines, game)?.text ?: return null
            val profile = store.assist(game)
            if (profile.popups.any { matchesText(it.title,title) || it.scriptId == script.id } ||
                profile.returnId == script.id) return null
            detect(index,title,open,lines)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    /** Global registration never mutates the original steps. Optional mode only changes this script. */
    fun accept(index: Int, expected: NoticeSample, global: Boolean): Script {
        val open = requireNotNull(frame(script.steps[index].before)) { "录制画面已丢失" }
        val sample = try { requireNotNull(suggest(index,open,matcher.read(open))) { "录制证据或规则已变化，请重新检查" } }
        finally { open.recycle() }
        check(expected.title == sample.title && sample.crop.contentEquals(expected.crop) &&
            sample.action.copy(image=expected.action.image) == expected.action) { "关闭目标已变化，请重新检查" }
        return synchronized(store) {
            val cfg = store.assist(game)
            check(store.scripts().singleOrNull { it.id == script.id } == script &&
                cfg.popups.none { it.scriptId == script.id || matchesText(it.title,sample.title) } &&
                cfg.returnId != script.id) { "脚本或响应规则已修改" }
            val action = sample.action
            if (!global) {
                val changed = action.copy(name=script.steps[index].name,delayMs=script.steps[index].delayMs,
                    onTimeout=TimeoutAction.SKIP_STEP,timeoutMs=3000)
                val revised = script.replaceSibling(index,changed)
                checkScript(revised,1,null)
                store.snapshot(script,action.image,sample.crop)
                store.save(revised)
                return@synchronized revised
            }
            store.saveNotice(script,sample,script.id)
            script
        }
    }
}

/** A paused demonstration has its own recording ID. Its close tap is never inserted into the route. */
internal fun Store.saveNotice(
    script: Script, sample: NoticeSample, recordingId: String, frames: Map<String,ByteArray> = emptyMap(),
) = synchronized(this) {
    val cfg = assist(script.game)
    check(scripts().singleOrNull { it.id == script.id } == script && cfg.returnId != script.id &&
        cfg.popups.none { it.scriptId == script.id || matchesText(it.title,sample.title) }) {
        "脚本已变化或已有同名规则，请在「主页与弹窗」核对"
    }
    val owner = Script(script.game, "公告响应 · ${sample.title}", listOf(sample.action))
    checkScript(owner,1,null)
    val rule = PopupRule(sample.title,owner.id,stepsDigest=owner.popupDigest(),learnedFrom=recordingId)
    rule.requireHelper(owner)
    val updated = cfg.copy(popups=cfg.popups + rule).also { it.validate() }
    try {
        sample.action.mapAssets { name ->
            val data = if (name == sample.action.image) sample.crop else frames[name] ?: file(script,name).readBytes()
            snapshot(owner,name,data)
            name
        }
        save(owner)
        saveAssist(script.game,updated)
    } catch (e: Exception) {
        runCatching { delete(owner) }
        throw e
    }
    rule
}

package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.*
import kotlin.math.abs

internal data class IconHistory(val message: String, val suggestion: Enhancement? = null)

internal fun improvesHistory(old: List<Float>, fresh: List<Float>, negatives: List<Float>, threshold: Float): Boolean =
    old.size in 3..4 && fresh.size == old.size && old.all { it.isFinite() } &&
        fresh.all { it.isFinite() && it >= maxOf(.92f,threshold) } &&
        fresh.indices.all { fresh[it] >= old[it] - .01f } &&
        fresh.min() >= old.min() + .015f &&
        negatives.all { it.isFinite() && it < threshold - .04f }

/** Fit on older verified successes only. The newest success is a holdout.
 * Never use a failed tap as proof that the icon was absent. */
internal fun checkIconHistory(script: Script, step: Step, store: Store, vision: Vision): IconHistory? {
    if (!step.canCollectIcon()) return null
    val files = store.iconSamples(script,step)
    if (files.size < 2) return IconHistory("成功样本 ${files.size}/2 · 收齐后自动回测动态背景")
    val loaded = mutableListOf<Bitmap>()
    fun load(path: String) = requireNotNull(BitmapFactory.decodeFile(path)).also { loaded.add(it) }
    fun reject() = IconHistory("历史回测未通过或没有明显改善，保留当前蒙版")
    try {
        val box = requireNotNull(step.templateBox)
        val region = requireNotNull(step.region)
        val roi = Rect(region.left,region.top,region.right,region.bottom)
        val source = load(store.file(script,step.before).path)
        val template = load(store.file(script,step.image).path)
        if (source.width != script.game.width || source.height != script.game.height ||
            template.width != box.right-box.left || template.height != box.bottom-box.top) return reject()
        val original = vision.match(source,template,roi) ?: return reject()
        if (original.score < .96f || original.box.left != box.left || original.box.top != box.top) return reject()
        val older = files.drop(1).map { load(it.path) }
        val newer = load(files.first().path)
        if (older.any { !sameIconPage(source,it,box) || it.sameAs(newer) } || !sameIconPage(source,newer,box)) return reject()
        val profile = vision.optimizeIcon(source,box,older,region,step.enhance,maxOf(.92f,step.threshold))
            ?: return reject()
        if (profile.scores.size != older.size+1 || profile.settings == step.enhance || !profile.unique) return reject()
        val mask = MaskGrid.decode(profile.settings.mask)
        val old = mutableListOf<Float>()
        val scores = mutableListOf<Float>()
        val hits = mutableListOf<Rect>()
        val matcher = FrameMatcher(script,store,vision)
        val trial = step.copy(enhance = profile.settings)
        for (frame in listOf(source) + older + newer) {
            val hit = matcher.find(trial,frame,emptyList())?.takeIf { it.positive } ?: return reject()
            val evidence = matcher.evidence ?: return reject()
            val dx = hit.x-step.x
            val dy = hit.y-step.y
            if (abs(dx)>6 || abs(dy)>6 || evidence.secondScore >= evidence.score-.055f ||
                evidence.box.width()!=template.width || evidence.box.height()!=template.height ||
                !step.sameCore(source,frame,dx,dy,mask)) return reject()
            hits.add(evidence.box)
            scores.add(evidence.score)
            val prior = if (step.enhance.imageActive) vision.matchEnhanced(frame,template,roi,step.enhance,step.threshold)
                else vision.match(frame,template,roi)
            if (prior != null && prior.score >= step.threshold && (abs(prior.box.left-evidence.box.left)>2 ||
                    abs(prior.box.top-evidence.box.top)>2)) return reject()
            old.add(prior?.score ?: 0f)
        }
        if (older.indices.none { movingBackground(older[it],newer,hits[it+1],hits.last(),mask) }) return reject()
        val negatives = step.imageGroup?.negative.orEmpty().map { file ->
            val negative = load(store.file(script,file).path)
            if (negative.width != template.width || negative.height != template.height) return reject()
            vision.matchEnhanced(negative,template,null,profile.settings,step.threshold)?.score ?: return reject()
        }
        if (!improvesHistory(old,scores,negatives,step.threshold)) return reject()
        return IconHistory("原图与 ${files.size} 张不同背景样本均命中，最新一次独立验证 · 反例 ${negatives.size} 张\n" +
            "最低匹配分 ${(old.min()*100).toInt()}% → ${(scores.min()*100).toInt()}% · 保存步骤后生效",profile.settings)
    } finally { loaded.forEach { it.recycle() } }
}

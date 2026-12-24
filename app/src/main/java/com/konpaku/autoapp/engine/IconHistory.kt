package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.*
import kotlin.math.abs

internal data class IconHistory(
    val message: String, val suggestion: Enhancement? = null, val comparison: List<String> = emptyList(),
    val baseline: Int = 0, val improved: Int = 0,
)

private fun Float.percent() = if (isFinite()) "${(this * 100).toInt()}%" else "无法验证"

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
    val comparison = mutableListOf<String>()
    fun reject(reason: String = "历史回测未通过") =
        IconHistory("$reason，保留当前规则",comparison = comparison.toList())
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
        val training = listOf(source) + older
        val negatives = step.imageGroup?.negative.orEmpty().map { file ->
            val negative = load(store.file(script,file).path)
            if (negative.width != template.width || negative.height != template.height) return reject("反例尺寸不符")
            negative
        }
        fun prior(frame: Bitmap) = if (step.enhance.imageActive)
            vision.matchEnhanced(frame,template,roi,step.enhance,step.threshold)
            else vision.match(frame,template,roi)
        val priorHits = training.map(::prior)
        val baseline = priorHits.map { it?.score ?: 0f }
        fun testNegatives(settings: Enhancement) = negatives.map { negative ->
            vision.matchEnhanced(negative,template,null,settings,step.threshold)?.score ?: Float.NaN
        }
        fun row(name: String, scores: List<Float>, wrong: List<Float>) =
            "$name · 正例最低 ${scores.min().percent()} · " +
                (wrong.maxOrNull()?.let { "反例最高 ${it.percent()}" } ?: "未提供反例")
        comparison += row(if (step.enhance.imageActive) "当前规则" else "原图",baseline,testNegatives(step.enhance))
        val candidates = mutableListOf<IconProfile>()
        vision.optimizeIcon(source,box,older,region,step.enhance,maxOf(.92f,step.threshold)) {
            if (it.unique && it.settings != step.enhance && it.scores.size == training.size) candidates += it
        }
        if (candidates.isEmpty()) return reject("没有能稳定定位的其他方案")
        if (step.enhance.imageActive)
            comparison += row("原图", candidates.first().originalScores, testNegatives(Enhancement()))
        val trials = candidates.map { p ->
            IconTrial(p.scores,p.minLead,testNegatives(p.settings),
                color = !p.settings.edges && !p.settings.iconGray && !p.settings.gray)
        }
        val winner = trials.winner(baseline, step.threshold)
        trials.forEachIndexed { i, trial ->
            val status = trial.rejected(baseline, step.threshold) ?: if (i == winner) "入选" else "备选"
            val name = candidates[i].method.substringAfter(" · ")
            comparison += row("${i+1}. $name",trial.scores,trial.negatives) + " · $status"
        }
        if (winner == null) return reject("没有通过正反例检查的方案")
        // Keep the holdout out of both feature extraction and model selection. A failed
        // check rejects the recommendation; never try the next candidate on this frame.
        val profile = candidates[winner]
        val mask = MaskGrid.decode(profile.settings.mask)
        val old = mutableListOf<Float>()
        val scores = mutableListOf<Float>()
        val hits = mutableListOf<Rect>()
        val matcher = FrameMatcher(script,store,vision)
        val trial = step.copy(enhance = profile.settings)
        for ((i, frame) in (training + newer).withIndex()) {
            val failure = if (i < training.size) "实际回放规则复核未通过" else "最新样本独立验证未通过"
            val hit = matcher.find(trial,frame,emptyList())?.takeIf { it.positive } ?: return reject(failure)
            val evidence = matcher.evidence ?: return reject()
            val dx = hit.x-step.x
            val dy = hit.y-step.y
            if (abs(dx)>6 || abs(dy)>6 || !evidence.secondScore.isFinite() || evidence.secondScore >= evidence.score-.055f ||
                evidence.box.width()!=template.width || evidence.box.height()!=template.height ||
                !step.sameCore(source,frame,dx,dy,mask)) return reject("$failure（位置、相似目标或图标状态异常）")
            hits.add(evidence.box)
            scores.add(evidence.score)
            val originalHit = if (i < training.size) priorHits[i] else prior(frame)
            if (originalHit != null && originalHit.score >= step.threshold && (abs(originalHit.box.left-evidence.box.left)>2 ||
                    abs(originalHit.box.top-evidence.box.top)>2)) return reject("命中位置与原规则冲突")
            old.add(originalHit?.score ?: 0f)
        }
        comparison += "独立验证 · 原规则 ${old.last().percent()} → 入选方案 ${scores.last().percent()}"
        if (older.indices.none { movingBackground(older[it],newer,hits[it+1],hits.last(),mask) })
            return reject("未确认背景持续变化")
        if (!improvesHistory(old,scores,trials[winner].negatives,step.threshold)) return reject("独立验证后没有可靠改善")
        return IconHistory("推荐 ${profile.method} · 原图与 ${files.size} 张样本均命中，最新一次独立验证 · 反例 ${negatives.size} 张\n" +
            "最低匹配分 ${old.min().percent()} → ${scores.min().percent()} · 保存步骤后生效",profile.settings,comparison,
            (old.min()*100).toInt(),(scores.min()*100).toInt())
    } finally { loaded.forEach { it.recycle() } }
}

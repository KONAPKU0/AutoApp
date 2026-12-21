package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isTap
import kotlin.math.roundToInt

/** Only the enum name can be sent on demand. Detailed evidence and samples stay local. */
internal enum class FailurePattern(val title: String, val guidance: String) {
    PROTECTED("需要人工核实", "先在游戏里核对，不修改识别或等待规则。"),
    CONNECTION("设备连接异常", "恢复设备服务和虚拟屏，再核对游戏所在页面。"),
    UNCERTAIN("操作已尝试，结果待核实", "检查游戏里的实际结果。不要再次点击或重新提交。"),
    POPUP("弹窗打断了流程", "先检查提示内容。固定公告可录制单独的关闭步骤。"),
    SIZE("画面尺寸不一致", "按录制时的方向和分辨率重新打开虚拟屏。"),
    COLLISION("点击前就能匹配结果", "在完成检查中改选仅在目标页出现的标志，再用操作前画面反查。延长等待无法消除冲突。"),
    AMBIGUOUS("目标不唯一或被反例拦截", "缩小搜索范围，核对相似图标和反例。保留当前阈值。"),
    MOVED("目标位置有变化", "核对异常截图中的同名按钮。只在确认为同一入口后更新识别范围。"),
    LOADING("超时时仍在加载", "核对网络和加载提示。可以延长等待，不增加点击次数。"),
    WRONG_PAGE("可能停在其他页面", "先对照上一步的完成检查，确认页面衔接。"),
    NEAR("图标分数接近门槛", "先对比背景和图标主体。可试用历史蒙版，避免降低阈值误点相似图标。"),
    SLOW("等待时间可能偏短", "成功记录中的查找时间多次接近等待上限。延长等待后再观察。"),
    REPEATED("同一规则多次找不到目标", "检查入口是否变更或活动已下线。优先更新当前步骤的素材。"),
    MISSING("现场未命中目标", "对照录制图检查当前入口，必要时重新框选并试识别。"),
    REVIEW("证据不足", "先核对现场和该步规则，暂不建议改动。")
}

internal data class MatchProof(
    val score: Float? = null, val minimum: Float? = null, val image: Boolean = false,
    val count: Int = 0, val veto: Boolean = false, val second: Float? = null,
    val matched: Boolean = false, val error: Boolean = false,
) {
    val contested get() = veto || count > 1 || (score != null && second != null && second >= score - .055f)
    val near get() = image && score != null && minimum != null && score < minimum && score >= minimum - .08f
    fun line(label: String): String? {
        fun percent(value: Float) = "${(100 * value).roundToInt()}%"
        if (error) return "$label · 无法复核"
        val items = buildList {
            if (score != null && minimum != null) add((if (image) "图标" else "文字") +
                " ${percent(score)}，要求 ${percent(minimum)}")
            if (second != null && contested) add("次高 ${percent(second)}")
            if (count > 1) add("同名目标 $count 个")
            if (veto) add("校验拦截")
        }
        return if (items.isEmpty()) null else label + " · " + items.joinToString(" · ")
    }
}

internal class LocalDiagnosis(
    val report: Diagnosis,
    val target: MatchProof = MatchProof(),
    val result: MatchProof = MatchProof(),
    val beforeResult: MatchProof? = null,
    observations: List<Observation> = emptyList(),
    val preconditionFailed: Boolean = false,
) {
    // Stability keys include the exact rule and address. Optional misses are not failures.
    val recent = Track(observations.takeLast(5))
    private val timeout = report.step?.timeoutMs ?: 0
    private val times = recent.samples.filter { it.result == AttemptResult.VERIFIED && it.lookup > 0 }.map { it.lookup }
    val slow = timeout > 0 && times.count { it >= timeout * .8 } >= 2
    val pattern = when {
        report.sensitive || report.local == Advice.MANUAL -> FailurePattern.PROTECTED
        report.pending -> FailurePattern.UNCERTAIN
        report.disconnected -> FailurePattern.CONNECTION
        report.popup || report.dialog != null -> FailurePattern.POPUP
        report.target == Finding.SIZE -> FailurePattern.SIZE
        report.step?.enabled != true || !report.hasFrame -> FailurePattern.REVIEW
        preconditionFailed || beforeResult?.matched == true -> FailurePattern.COLLISION
        target.contested || report.target == Finding.MULTIPLE -> FailurePattern.AMBIGUOUS
        report.timeout && report.loading -> FailurePattern.LOADING
        report.changedPage -> FailurePattern.WRONG_PAGE
        report.uniqueCandidate || report.target == Finding.MOVED -> FailurePattern.MOVED
        target.near -> FailurePattern.NEAR
        report.timeout && slow -> FailurePattern.SLOW
        recent.targets >= 2 && report.target == Finding.MISSING -> FailurePattern.REPEATED
        report.target == Finding.MISSING -> FailurePattern.MISSING
        else -> FailurePattern.REVIEW
    }

    val lines = buildList {
        target.line("现场目标")?.let { add(it) }
        result.line("现场结果")?.let { add(it) }
        if (beforeResult != null) add(when {
            beforeResult.error -> "未能核对录制前画面的结果标志"
            beforeResult.veto -> "录制前画面的结果候选存在争议，回放将阻止点击"
            beforeResult.matched -> "录制前画面也命中结果标志"
            else -> "录制前画面未命中结果标志"
        })
        if (preconditionFailed) add("执行时结果检查在点击前触发，已拦截本次点击")
        if (recent.samples.isNotEmpty()) {
            add("同一规则最近 ${recent.samples.size} 次 · 通过 ${recent.passed} · 找不到目标 ${recent.targets}" +
                " · 结果未确认 ${recent.results} · 可选跳过 ${recent.absent}")
            if (times.isNotEmpty()) add("成功时查找耗时 ${times.min()}–${times.max()} ms · 当前上限 $timeout ms")
        }
    }

    fun permitsEdit(record: TaskRecord): Boolean {
        val step = report.step ?: return false
        if (!step.enabled || step.reviewHint != null || step.sharedGroup != null ||
            record.state != TaskState.FAILED || !report.hasFrame || report.pending ||
            report.sensitive || report.disconnected || report.popup || report.dialog != null ||
            report.local == Advice.MANUAL || report.target == Finding.SIZE || target.contested || target.error ||
            result.error || beforeResult?.error == true || result.veto || beforeResult?.veto == true ||
            record.failureImage.isBlank() || record.failureImage == "failure.jpg" ||
            step.kind !in setOf(Kind.TAP_IMAGE, Kind.TAP_TEXT, Kind.WAIT_IMAGE, Kind.WAIT_TEXT) ||
            step.kind.isTap() && (!step.verifyResult || beforeResult == null) ||
            Safety.blocked(step.name) || step.text.split('|').any { Safety.approval(it) || Safety.blocked(it) }) return false
        val reason = record.reason.removePrefix(step.name + " · ")
        if (reason == record.reason) return false
        if (pattern == FailurePattern.COLLISION) return reason.startsWith("点击前已存在结果标志") &&
            preconditionFailed && target.matched && result.matched && !report.loading && !report.changedPage
        return reason.startsWith("等待目标超时") && report.timeout && !result.matched &&
            report.result in setOf(Finding.UNKNOWN,Finding.MISSING) && (!report.changedPage || report.loading)
    }
}

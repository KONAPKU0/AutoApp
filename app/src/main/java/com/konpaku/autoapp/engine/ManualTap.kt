package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

internal enum class TapDecision(val label:String,val detail:String) {
    ACCEPT("我已确认结果，继续","由你确认本步已完成，直接继续，不会再次点击。"),
    RETRY("再点击一次","重新识别原目标，确认结果尚未出现后只点一次。若上次操作已生效，可能重复执行。"),
    STEP("跳过该步","不再检查本次结果，继续下一步。已发出的点击无法撤销。"),
    SCRIPT("跳过本脚本","结束本脚本及其剩余轮次。手动流程继续后续脚本，托管可能需要核实。")
}

/** A fresh instance identifies one pause, even across repeated visits to the same step. */
internal class TapPrompt(val script:Script, val step:Step, val retryAllowed:Boolean) {
    fun allows(action:TapDecision) = action != TapDecision.RETRY || retryAllowed
}

/** Only the dispatch boundary spends the extra tap, including an uncertain binder response. */
internal class ManualRetry {
    var used = false
        private set
    fun available(step:Step) = !used && step.kind in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE)
    fun take(step:Step) {
        check(available(step)) { "此步不能再次点击" }
        used = true
    }
}

internal fun matchingRetry(original:Hit, found:Hit?, count:Int) =
    found != null && found.positive && count <= 1 && original == found

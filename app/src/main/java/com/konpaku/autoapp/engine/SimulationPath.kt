package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

internal enum class PathScenario(val title: String) {
    RECORDED("按截图"), YES("假设命中"), NO("否则分支"), TIMEOUT("目标超时"), ABSENT("可选缺席"),
    ALREADY("已完成"), LOADING("持续加载"), DUPLICATE("重复按钮"), POPUP("未知弹窗"),
    RESULT_TIMEOUT("完成超时")
}
internal data class PathEvent(val address: StepAddress, val round: String, val detail: String)
internal data class PathForecast(val events: List<PathEvent>, val summary: String)

/** No device, dispatch, or saved state. Hypothetical paths never contribute to the screenshot score. */
internal fun Script.simulatePath(report: SimulationReport, scenario: PathScenario,
                                 seconds: Int = DEFAULT_WAIT_SECONDS): PathForecast {
    val rows = report.rows.associateBy { it.address }
    val trace = mutableListOf<PathEvent>()
    var end: String? = null
    var injected = false
    var skipped = 0
    var budget = 4096
    fun recoveryPlan(): String = when (recovery.mode) {
        FailureMode.PAUSE -> "暂停等待处理"
        FailureMode.STOP -> "停止整个流程"
        FailureMode.HOME_SKIP -> if (report.homeReady) "须确认前序操作和回到主页，才可跳过脚本" else "主页未配置，暂停"
        FailureMode.HOME_RETRY, FailureMode.RESTART -> when {
            recovery.mode == FailureMode.HOME_RETRY && !report.homeReady -> "主页未配置，暂停"
            recovery.limit <= 0 -> "无剩余重试，暂停"
            else -> "须核对恢复条件 · ${recovery.mode.title}，最多 ${recovery.limit} 次"
        }
        FailureMode.RETRY -> "最多重新等待 ${recovery.limit} 次，仍未命中则暂停"
    }
    fun walk(block: List<Step>, owner: StepAddress?, positive: Boolean, round: String,
             start: Int = 0, limit: Int = block.size) {
        var i = start
        while (i < limit && end == null) {
            if (trace.size >= 240 || --budget < 0) { end="已截断，后续未推演"; return }
            val s = block[i]
            val address = StepAddress(i++,owner,positive)
            if (!s.enabled) continue
            fun note(message: String) { trace += PathEvent(address,round,message) }
            fun stop(reason: String) { note(reason); end=reason }
            val row = rows[address]
            val lookup = s.kind in setOf(Kind.WAIT_IMAGE,Kind.WAIT_TEXT,Kind.TAP_TEXT,Kind.TAP_IMAGE,Kind.IF)
            if (scenario == PathScenario.RECORDED) {
                if (row == null || row.attention) { stop("证据不足，需核对画面"); return }
                if (row.status == SimulationStatus.SKIP) { skipped++; note("命中跳过条件"); continue }
            }
            if (!injected && scenario == PathScenario.RESULT_TIMEOUT && s.kind.isTap() && s.verifyResult &&
                s.resultMarker(if (i < limit) block[i] else null) != null) {
                injected = true
                stop("已发出操作，完成条件超时，暂停核对；不适用目标缺席策略")
                return
            }
            if (!injected && lookup) {
                when (scenario) {
                    PathScenario.POPUP -> { injected=true; stop("未知弹窗，暂停核对"); return }
                    PathScenario.DUPLICATE -> if (s.kind.isTap()) {
                        injected=true; stop("按钮无法唯一区分，需核对区域"); return
                    }
                    PathScenario.LOADING -> {
                        injected=true
                        val extra = s.extraWaitLimit(seconds,recovery.mode,false)
                        val action = when (s.onTimeout) {
                            TimeoutAction.STOP -> "停止整个流程"
                            TimeoutAction.INHERIT -> recoveryPlan()
                            else -> "不能判定目标缺席，暂停"
                        }
                        stop("持续加载，等待 ${s.timeoutMs} ms，最多追加 $extra ms · $action")
                        return
                    }
                    PathScenario.ALREADY -> if (s.kind.isTap() &&
                        (s.otherwiseText.isNotBlank() || s.otherwiseImage.isNotBlank() || s.modeChange())) {
                        injected=true; skipped++; note("假设已确认完成标志，跳过本步"); continue
                    }
                    PathScenario.ABSENT, PathScenario.TIMEOUT -> if (scenario == PathScenario.TIMEOUT || s.onTimeout.skips) {
                        injected=true
                        if (s.lostJump) { stop("跳转目标失效，暂停"); return }
                        when (s.onTimeout) {
                            TimeoutAction.SKIP_STEP -> Unit
                            TimeoutAction.SKIP_NEXT -> i += s.skipCount.coerceIn(0,limit-i)
                            TimeoutAction.JUMP -> {
                                val target = address.index+s.jumpBy
                                if (target !in i until limit || !block[target].enabled) { stop("跳转目标失效，暂停"); return }
                                i = target
                            }
                            TimeoutAction.SKIP_SCRIPT -> {
                                skipped++
                                stop("假设没有待核实操作，跳过当前脚本，交回流程")
                                return
                            }
                            TimeoutAction.HOME_SKIP -> {
                                stop(if (!report.homeReady) "主页未配置，暂停" else "须核实前序操作并确认回到主页，才可跳过当前脚本")
                                return
                            }
                            TimeoutAction.INHERIT -> { stop("超时 · ${recoveryPlan()}，后续未推演"); return }
                            TimeoutAction.STOP, TimeoutAction.PAUSE -> { stop("超时 · ${s.onTimeout.title}"); return }
                        }
                        skipped += i-address.index
                        note("超时 · ${s.onTimeout.title}，" + if (i==limit) "到本段末尾" else "转第 ${i+1} 步")
                        continue
                    }
                    else -> Unit
                }
            }
            when (s.kind) {
                Kind.STOP -> stop("到达停止指令")
                Kind.LOOP -> {
                    val width = s.demonstratedWidth
                    val rounds = if (width>0) s.yes.size/width else s.count
                    if (s.yes.isEmpty() || rounds<1 || width<0 || width>0 && s.yes.size%width!=0) {
                        stop("循环内容无效"); return
                    }
                    if (!injected && scenario==PathScenario.ALREADY && width>0 && s.exitGuard(s.yes.first())!=null) {
                        injected=true; skipped++; note("假设连续确认结束标志，跳过剩余循环"); continue
                    }
                    if (scenario==PathScenario.RECORDED && width>0 && s.exitGuard(s.yes.first())!=null) {
                        stop("单帧无法确认循环结束条件"); return
                    }
                    note("循环 $rounds 轮")
                    for (n in 0 until rounds) {
                        if (end!=null) return
                        val from = n*width
                        walk(s.yes,address,true,round+"${n+1}/$rounds 轮 · ",from,if (width>0) from+width else s.yes.size)
                    }
                }
                Kind.IF -> if (s.pageRoutes.isNotEmpty()) {
                    if (scenario==PathScenario.RECORDED) { stop("页面样图仅验证规则，无法推断当前页面"); return }
                    val page = if (scenario==PathScenario.NO) s.pageRoutes.lastIndex else 0
                    val action = s.pageRoutes[page]
                    val marker = s.yes.getOrNull(page) ?: run { stop("缺少页面规则"); return }
                    if (action == -1) { skipped++; note("「${marker.name}」按设置跳过") }
                    else if (action !in s.no.indices) stop("页面动作失效")
                    else {
                        note("假设命中「${marker.name}」")
                        walk(s.no,address,false,round,action,action+1)
                    }
                } else {
                    val side = if (scenario==PathScenario.RECORDED) row?.source?.side else scenario!=PathScenario.NO
                    if (side==null) { stop("分支未确认"); return }
                    note(if(side) "进入匹配分支" else "进入否则分支")
                    walk(if(side) s.yes else s.no,address,side,round)
                }
                else -> note(if (scenario==PathScenario.RECORDED) "录制画面命中" else "假设本步通过")
            }
        }
    }
    walk(steps,null,true,"")
    val none = !injected && scenario !in setOf(PathScenario.RECORDED,PathScenario.YES,PathScenario.NO)
    return PathForecast(trace, (end ?: "推演到末尾") + " · 跳过 $skipped 项" + if (none) " · 未遇适用步骤" else "")
}

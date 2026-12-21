package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.matchesText
import java.util.UUID

/** A null destination is an explicitly chosen skip. Only the editor can create rules. */
internal data class PageRule(val page: SavedPage, val index: Int?)

internal fun Script.pageSuggestions(page: SavedPage): List<Int> = steps.indices.filter { i ->
    val step = steps[i]
    val text = listOf(page.title, page.word.text)
    step.enabled && !step.lostJump && step.pageRoutes.isEmpty() &&
        step.onTimeout !in setOf(TimeoutAction.JUMP, TimeoutAction.SKIP_NEXT) &&
        (step.onTimeout.skips || text.any { matchesText(it, step.text) } ||
            step.imageGroup?.anchor?.text == page.word.text ||
            steps.getOrNull(i-1)?.outcome?.text?.let { target -> text.any { matchesText(it,target) } } == true)
}.take(5)

internal fun Script.withPageRoutes(rules: List<PageRule>, images: List<String>): Script {
    require(rules.size in 2..8 && images.size == rules.size) { "请至少选择两个页面，最多八个" }
    require(rules.map { it.page.image }.distinct().size == rules.size) { "请勿重复选择同一页面" }
    val indices = rules.mapNotNull { it.index }.distinct().sorted()
    require(indices.isNotEmpty() && indices.all { it in steps.indices && steps[it].enabled }) {
        "至少绑定一个启用的步骤"
    }
    val range = indices.first()..indices.last()
    require(indices.size == range.count()) { "请绑定连续的步骤，避免移动未选中的操作" }
    steps.forEachIndexed { i, item ->
        val destination = when (item.onTimeout) {
            TimeoutAction.JUMP -> i + item.jumpBy
            TimeoutAction.SKIP_NEXT -> steps.afterSkip(i, item.skipCount)
            else -> null
        }
        require(destination == null || (i !in range && destination !in range)) {
            "第 ${i+1} 步的跳转涉及所选步骤，请先调整超时设置"
        }
    }
    val markers = rules.mapIndexed { i, row ->
        row.page.checkPage(game)
        row.page.waitFor(game, images[i]).copy(name = row.page.name, onTimeout = TimeoutAction.PAUSE)
    }
    // Detach each action separately. A tap keeps its own inherited completion marker.
    val moved = indices.map { selection(setOf(it)).single() }
    val route = Step("按页面执行 · ${markers.size} 种状态", Kind.IF, yes = markers, no = moved,
        stableObservation = true, allowRetry = false, manual = true, onTimeout = TimeoutAction.PAUSE,
        pageRoutes = rules.map { row -> row.index?.let { indices.indexOf(it) } ?: -1 })
    return insertSteps(indices.first(),indices.size,listOf(route)).also { checkScript(it,1,null) }
}

internal fun Store.applyPageRoutes(script: Script, rules: List<PageRule>): Script = synchronized(this) {
    val cfg = assist(script.game)
    require(scripts().singleOrNull { it.id == script.id } == script && rules.all { it.page in cfg.pages }) {
        "脚本或页面已改变，请重新选择"
    }
    require(cfg.returnId != script.id && cfg.popups.none { it.scriptId == script.id }) {
        "请先解除主页或弹窗响应脚本的绑定"
    }
    val images = rules.map { "page-${UUID.randomUUID()}.png" }
    val revised = script.withPageRoutes(rules, images)
    val files = rules.map { file(profileAssets(script.game), it.page.image) }
    require(files.all { it.isFile && it.length() in 1..1_048_576 }) { "页面图片丢失，请重新记录" }
    files.forEachIndexed { i, src -> snapshot(script,images[i],src.readBytes()) }
    save(revised)
    revised
}

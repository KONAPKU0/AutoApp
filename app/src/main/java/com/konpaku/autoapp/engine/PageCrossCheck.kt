package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Local, opt-in simulation evidence. Separate from page crops and script export. */
internal suspend fun savePageReference(
    game: Game, page: SavedPage, device: IGameDevice, store: Store, vision: Vision
) {
    page.checkPage(game)
    check(device.valid(game.pkg)) { "游戏窗口已改变" }
    val bytes = device.frame()?.takeIf { it.size in 1..1_048_576 } ?: error("无法读取当前页面")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
    check(bounds.outWidth == game.width && bounds.outHeight == game.height &&
        game.width.toLong() * game.height in 1..10_000_000L) { "页面分辨率不符" }
    val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: error("无法解码当前页面")
    val profile = profileAssets(game)
    try {
        val matcher = FrameMatcher(profile,store,vision)
        val labels = matcher.read(bitmap)
        val cfg = store.assist(game)
        check(safeLearningScreen(labels) && selectPopup(cfg.popups,popupWords(labels)) == null) { "请先等待加载结束并关闭弹窗" }
        check(matcher.find(page.waitFor(game),bitmap,labels) != null) { "请先切换到「${page.name}」" }
        currentCoroutineContext().ensureActive()
        check(device.valid(game.pkg)) { "游戏窗口已改变" }
        synchronized(store) {
            check(page in store.assist(game).pages) { "页面已修改" }
            val path = store.pageReference(game,page).toPath()
            Files.createDirectories(path.parent)
            val temp = Files.createTempFile(path.parent,"capture",".tmp")
            try {
                Files.write(temp,bytes)
                Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } finally { Files.deleteIfExists(temp) }
        }
    } finally { bitmap.recycle() }
}

/** A recorded action can be shared among pages. Only use its pre-frame for an unambiguous binding. */
internal fun Store.pageExample(script: Script, branch: Step, index: Int): SimulationSample? {
    val marker = branch.yes[index]
    val profile = profileAssets(script.game)
    val saved = assist(script.game).pages.singleOrNull {
        it.name == marker.name && it.box == marker.imageGroup?.box && it.word == marker.imageGroup?.anchor
    }
    if (saved != null) {
        val sample = pageReference(script.game,saved)
        val local = file(profile,saved.image)
        val bound = file(script,marker.image)
        if (sample.isFile && local.length() in 1..1_048_576 && local.length() == bound.length() &&
            local.readBytes().contentEquals(bound.readBytes()))
            return SimulationSample("页面库样图",SampleKind.TARGET,sample)
    }
    val action = branch.pageRoutes[index]
    val path = marker.before.ifBlank {
        if (action < 0 || branch.pageRoutes.count { it == action } != 1) ""
        else branch.no.getOrNull(action)?.before.orEmpty()
    }
    if (path.isBlank()) return null
    return SimulationSample(if (marker.before.isBlank()) "操作前画面" else "标志画面",SampleKind.TARGET,file(script,path))
}

/** Each saved full frame must match precisely its own rule, including the independent OCR anchor. */
internal fun Step.classifyPageSample(expected: Int, matches: (Step) -> Boolean): SimulationProbe {
    val hits = yes.indices.filter { matches(yes[it]) }
    return when {
        hits.isEmpty() -> SimulationProbe(SimulationStatus.FAILED,"未命中任何页面")
        hits.size > 1 -> SimulationProbe(SimulationStatus.FAILED,"同时命中 " + hits.joinToString("、") { yes[it].name })
        hits.single() != expected -> SimulationProbe(SimulationStatus.FAILED,"误入「${yes[hits.single()].name}」")
        else -> {
            val slot = pageRoutes[expected]
            val next = if (slot == -1) "按规则跳过" else "进入「${no[slot].name}」"
            SimulationProbe(SimulationStatus.MATCH,"唯一命中，$next")
        }
    }
}

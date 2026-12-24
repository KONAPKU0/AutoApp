package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.isTap
import java.io.File
import kotlinx.serialization.Serializable
import java.util.UUID

/** Stored in a game/display profile. Applied pages get a copy so deleting a page cannot break a script. */
@Serializable
data class SavedPage(val name: String, val image: String, val title: String, val box: Region, val word: WordAnchor) {
    internal fun waitFor(game: Game, asset: String = image) = Step("等待「$name」",Kind.WAIT_IMAGE,
        image = asset, threshold = .90f, timeoutMs = 15_000L, manual = true,
        stableObservation = true, imageGroup = ImageGroup(box, anchor = word),
        region = Region(maxOf(0,box.left - 20),maxOf(0,box.top - 20),
            minOf(game.width,box.right + 20),minOf(game.height,box.bottom + 20)))

    internal fun checkPage(game: Game) {
        require(name.isNotBlank() && name.length <= 32 && title.isNotBlank() && title.length <= 20 &&
            image.matches(Regex("page-[a-zA-Z0-9-]{1,80}[.]png")) && box.left >= 0 && box.top >= 0 &&
            box.right in 1..game.width && box.bottom in 1..game.height &&
            box.right - box.left in 12..480 && box.bottom - box.top in 8..128 &&
            word.text != title && maxOf(kotlin.math.abs(word.dx.toLong()),kotlin.math.abs(word.dy.toLong())) in 40L..400L
        ) { "页面标志无效" }
        checkScript(Script(game,name,listOf(waitFor(game))),1,null)
    }
}

/** Re-use the normal wait and result engine, never a custom path that can inject touches. */
internal fun Script.withPage(page: SavedPage, asset: String, index: Int, finish: Boolean): Script {
    page.checkPage(game)
    val wait = page.waitFor(game, asset)
    val result = if (!finish) insertSteps(index,0,listOf(wait)) else {
        val target = steps[index]
        require(target.enabled && target.kind.isTap()) { "只能为启用的点击设置完成检查" }
        val marker = Outcome(image=asset,region=wait.region,threshold=wait.threshold,imageGroup=wait.imageGroup)
        replaceSibling(index,target.copy(verifyResult=true,manual=true,outcome=marker))
    }
    return result.also { checkScript(it,1,null) }
}

internal fun Store.applyPage(script: Script, page: SavedPage, index: Int, finish: Boolean): Script = synchronized(this) {
    val config = assist(script.game)
    require(scripts().singleOrNull { it.id == script.id } == script && page in config.pages) {
        "脚本或页面已改变，请重新选择"
    }
    require(config.returnId != script.id && config.popups.none { it.scriptId == script.id }) {
        "请先解除主页或弹窗响应脚本的绑定"
    }
    val src = file(profileAssets(script.game),page.image)
    require(src.isFile && src.length() in 1..1_048_576) { "页面图片已丢失，请重新记录" }
    val alias = "page-${UUID.randomUUID()}.png"
    val revised = script.withPage(page,alias,index,finish)
    snapshot(script,alias,src.readBytes())
    save(revised)
    revised
}

/** Deliberately outside the flat asset namespace used for script execution and archive exports. */
internal fun Store.pageReference(game: Game, page: SavedPage): File {
    page.checkPage(game)
    return File(file(profileAssets(game),"page-samples"),page.image.removeSuffix(".png") + ".jpg")
}

internal fun Store.removePage(game: Game, page: SavedPage) = synchronized(this) {
    val config = assist(game)
    require(page in config.pages) { "页面已变更" }
    val updated = config.copy(pages=config.pages - page)
    saveAssist(game,updated)
    if (updated.pages.none { it.image == page.image }) pageReference(game,page).delete()
    // Imported profiles may reuse a crop for a home marker, including its negative samples.
    val inUse = updated.pages.any { it.image == page.image } || updated.anchors.any { anchor ->
        anchor.image == page.image || anchor.alternate?.image == page.image ||
            anchor.variants.any { it.image == page.image } || page.image in anchor.imageGroup?.assets.orEmpty()
    }
    if (!inUse) file(profileAssets(game),page.image).delete()
}

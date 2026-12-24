package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.*
import kotlin.math.abs

/** The proposal carries only the new region, never a gesture or action supplied by a recognizer. */
internal data class LayoutChange(val script:Script,val stamp:String,val address:StepAddress,
                                 val region:Region,val dx:Int,val dy:Int,val score:Float)
internal data class LayoutRefresh(val game:Game,val version:Long,val changes:List<LayoutChange>,
                                  val checked:Int,val unchanged:Int)

internal fun Step.layoutEligible():Boolean {
    if (!enabled || region==null || imageGroup!=null || !verifyResult || outcome==null ||
        before.isBlank() || after.isBlank() || after==before || otherwiseText.isNotBlank() ||
        otherwiseImage.isNotBlank() || reviewHint!=null || !safeLayoutAction()) return false
    return when(kind) {
        Kind.TAP_TEXT -> image.isEmpty() && text.length in 2..40 && '|' !in text &&
            !enhance.filtersActive && !modeChange()
        Kind.TAP_IMAGE -> image.isNotBlank() && templateBox!=null && threshold>=.88f
        else -> false
    }
}

private fun Step.safeLayoutAction():Boolean {
    val terms=listOf(name,text)
    return terms.none { Safety.blocked(it) || Safety.approval(it) || consequential.containsMatchIn(normalized(it)) ||
        Regex("代行|派遣|体力|體力|出[击擊撃]|强化|強化|[战戰]斗|抽取|使用|消耗|削除|分解|确定|確認|決定|redeem|dispatch|consume|sell|delete|claim",
            RegexOption.IGNORE_CASE).containsMatchIn(it) }
}

internal fun Step.layoutSearch(game:Game):Region? {
    val r=region ?: return null
    val xpad=minOf(game.width/8,132)
    val ypad=minOf(game.height/8,90)
    return Region(maxOf(0,r.left-xpad),maxOf(0,r.top-ypad),
        minOf(game.width,r.right+xpad),minOf(game.height,r.bottom+ypad))
}

internal fun Step.adjustedLayout(game:Game,box:Region,dx:Int,dy:Int):Region? {
    val original=region ?: return null
    val limit=layoutSearch(game) ?: return null
    if (maxOf(abs(dx),abs(dy))<6 || abs(dx)>minOf(game.width/8,132) || abs(dy)>minOf(game.height/8,90)) return null
    if (box.left<limit.left || box.right>limit.right || box.top<limit.top || box.bottom>limit.bottom ||
        box.left>=box.right || box.top>=box.bottom) return null
    val result=Region(minOf(original.left,maxOf(limit.left,box.left-6)),
        minOf(original.top,maxOf(limit.top,box.top-6)),maxOf(original.right,minOf(limit.right,box.right+6)),
        maxOf(original.bottom,minOf(limit.bottom,box.bottom+6)))
    return result.takeIf { permitsLayout(game,it) }
}

private fun Step.permitsLayout(game:Game,expanded:Region):Boolean {
    val old=region ?: return false
    val limit=layoutSearch(game) ?: return false
    val w=expanded.right-expanded.left
    val h=expanded.bottom-expanded.top
    return expanded!=old && expanded.left in limit.left..old.left && expanded.top in limit.top..old.top &&
        expanded.right in old.right..limit.right && expanded.bottom in old.bottom..limit.bottom &&
        w in 1..minOf(400,game.width/2) && h in 1..minOf(256,game.height/2) &&
        w.toLong()*h<=game.width.toLong()*game.height/6
}

internal fun Step.realigned(region:Region,version:Long) =
    copy(region=region,layoutVersion=version,manual=true,aiNote=null)

internal fun Store.applyLayout(plan:LayoutRefresh,selected:Set<Int>,version:Long):Int = synchronized(this) {
    require(version>0 && version==plan.version) { "游戏版本已改变，请重新检测" }
    require(selected.isNotEmpty() && selected.all { it in plan.changes.indices })
    val owner=profileAssets(plan.game)
    val library=scripts().associateBy { it.id }
    require(owner.id !in library)
    val changes=selected.map { plan.changes[it] }.groupBy { it.script.id }.values.map { entries ->
        val original=entries.first().script
        require(library[original.id]==original && original.game.compatibleWith(plan.game) &&
            !isAuxiliary(original) && publicationDigest(original)==entries.first().stamp) {
            "「${original.name}」或素材已改变，请重新检测"
        }
        val addresses=original.libraryButtons().mapTo(mutableSetOf()) { it.at }
        var updated=original
        for (item in entries) {
            require(item.script==original && addresses.remove(item.address))
            val old=item.address.step(original)
            require(old.layoutEligible() && old.permitsLayout(original.game,item.region) &&
                item.score.isFinite() && item.score>=.9f)
            updated=item.address.replace(updated,old.realigned(item.region,version))
        }
        checkScript(updated,1,null)
        original to updated
    }
    commitPublication(owner,changes,targets=true)
    changes.size
}

package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** A route is a list of references to demonstrated actions, never an executable script.
 * Permissions are local only. They are not part of backup, import or script history. */
@Serializable
internal data class NavEdge(
    val source:String, val index:Int, val from:String, val to:String, val proof:String,
)

@Serializable
internal data class NavigationPermit(val revision:String, val edges:List<NavEdge>)

/** No arbitrary tie-breaking between visually plausible alternatives. Even two buttons
 * leaving the same page for the same destination need an explicit choice in the editor. */
internal fun List<NavEdge>.uniqueRoute(start:String, end:String):List<NavEdge>? {
    if (start==end || size !in 1..12) return null
    var frontier=listOf(emptyList<NavEdge>())
    repeat(3) {
        val next=frontier.flatMap { path ->
            val here=path.lastOrNull()?.to ?: start
            filter { e -> e.from==here && e.to!=start && path.none { it.to==e.to } }.map { path+it }
        }
        val routes=next.filter { it.last().to==end }
        if (routes.isNotEmpty()) return routes.singleOrNull()
        frontier=next
    }
    return null
}

internal fun Step.permitsNavigation() = enabled && kind==Kind.TAP_TEXT && navigationTarget() &&
    before.isNotBlank() && after.isNotBlank() && before!=after && allowRetry && verifyResult &&
    otherwiseText.isBlank() && otherwiseImage.isBlank() && onTimeout==TimeoutAction.INHERIT &&
    !lostJump && !breakAfter && !Safety.approval(name) && !Safety.blockedDescription(name) &&
    !consequential.containsMatchIn(name) && reviewHint==null && sharedGroup==null

internal fun Step.navigationGoal() = enabled && before.isNotBlank() && onTimeout==TimeoutAction.INHERIT &&
    !lostJump && sharedGroup==null && !Safety.blockedDescription(name) && !Safety.approval(name) &&
    (kind==Kind.WAIT_IMAGE || kind==Kind.WAIT_TEXT || kind==Kind.TAP_TEXT && navigationTarget() && verifyResult) &&
    text.split('|').none { isLoadingLabel(it) || Safety.blocked(it) || Safety.approval(it) }

private fun navHash(label:String, files:List<File>):String {
    val digest=MessageDigest.getInstance("SHA-256")
    digest.update(label.toByteArray())
    for (f in files) {
        check(f.isFile && f.length() in 1L..8_388_608L) { "录制或页面素材不可用" }
        digest.update(MessageDigest.getInstance("SHA-256").digest(f.readBytes()))
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun Store.navRevision(script:Script, pages:List<SavedPage>):String {
    val profile=profileAssets(script.game)
    return navHash(profile.id+"|"+script.id+"|"+script.popupDigest()+"|"+Json.encodeToString(pages),
        pages.map { file(profile,it.image) })
}

internal fun Store.navProof(source:Script,index:Int):String {
    val step=source.steps[index]
    check(step.permitsNavigation())
    return navHash(source.id+"|"+index+"|"+Json.encodeToString(step),
        listOf(file(source,step.before),file(source,step.after)))
}

private fun Store.navFile(script:Script) = File(file(script,"navigation-local"),"approval.json")

internal fun Store.navigationPermit(script:Script):NavigationPermit? {
    val f=navFile(script)
    if (!f.isFile || f.length() !in 1..16_384L) return null
    return runCatching { Json.decodeFromString<NavigationPermit>(f.readText()) }
        .getOrNull()?.takeIf { it.edges.size in 1..12 }
}

internal fun Store.boundNavigation(
    script:Script, permit:NavigationPermit, cfg:GameAssist=assist(script.game),
):Map<NavEdge,Script> {
    check(!script.shared && permit.edges.size in 1..12 && cfg.pages.size>=2 &&
        permit.revision==navRevision(script,cfg.pages)) { "脚本或页面标志已变更，请重新核对路径" }
    val current=scripts().associateBy { it.id }
    check(current[script.id]==script) { "脚本已变更，请重新打开" }
    val names=cfg.pages.map { it.name }.toSet()
    return permit.edges.associateWith { edge ->
        val source=current[edge.source]
        check(source!=null && source.game.compatibleWith(script.game) && !source.shared &&
            edge.from in names && edge.to in names && edge.from!=edge.to &&
            edge.index in source.steps.indices && source.steps[edge.index].permitsNavigation() &&
            navProof(source,edge.index)==edge.proof) { "导航步骤已变更，请重新核对路径" }
        source
    }
}

internal fun Store.approveNavigation(script:Script, permit:NavigationPermit?) = synchronized(this) {
    val f=navFile(script)
    if (permit==null) check(!f.exists() || f.delete()) { "未能停用，请重试" }
    else {
        check(boundNavigation(script,permit).size==permit.edges.size)
        writeNavigation(script,Json.encodeToString(permit).toByteArray())
    }
}

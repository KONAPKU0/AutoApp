package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.*
import kotlin.math.abs

internal inline fun Store.readTargetFrame(script:Script,path:String,inspect:(Bitmap)->Unit) {
    require(path.isNotBlank()) { "缺少录制画面" }
    val picture=file(script,path)
    val size=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(picture.path,size)
    check(size.outWidth==script.game.width && size.outHeight==script.game.height &&
        size.outWidth.toLong()*size.outHeight in 1..10_000_000L) { "录制画面规格不符" }
    val bitmap=checkNotNull(BitmapFactory.decodeFile(picture.path)) { "无法读取录制画面" }
    try { inspect(bitmap) } finally { bitmap.recycle() }
}

/** Read-only. Source and recipient each keep their own gesture, page and result evidence. */
private fun Store.replayButton(script:Script, at:StepAddress, candidate:Step, vision:Vision,
                               assets:Map<String,ByteArray>):String {
    checkScript(at.replace(script,candidate),1,null)
    val matcher=FrameMatcher(script,this,vision,drafts=assets,inspectModel=true,verifyingTarget=true, scripted = true)
    val marker=candidate.resultMarker(at.block(script).steps.getOrNull(at.index+1))
    readTargetFrame(script,candidate.before) { image ->
        val labels=matcher.read(image)
        check(safeIconPage(labels,candidate.x,candidate.y)) { "加载中或需要人工核实" }
        val hit=checkNotNull(matcher.find(candidate,image,labels)) {
            if (matcher.vetoed) "识别有歧义或出现排除样本" else "未命中录制位置"
        }
        check(hit.positive && !hit.approval && !matcher.vetoed && matcher.matchCount<=1) { "有歧义或需要人工核实" }
        check(abs(hit.x-candidate.x)<=12 && abs(hit.y-candidate.y)<=12) { "点击位置偏移超过 12 像素" }
        val match=matcher.testedImage
        if (match!=null) check(match.score>=.90f && match.score-match.secondScore>.055f) { "相似模板过近或分数不足" }
        if (marker!=null) check(!matcher.arrived(marker,image,labels,beforeTap=true) && !matcher.vetoed) {
            "点击前已存在完成标志或标志冲突"
        }
    }
    if (marker==null) return "录制目标通过 · 无完成标志，仅核对位置"
    readTargetFrame(script,candidate.after) { image ->
        val labels=matcher.read(image)
        check(safeLearningScreen(labels) && matcher.arrived(marker,image,labels) && !matcher.vetoed) {
            "操作后未核实原完成标志"
        }
    }
    return "录制目标和原完成标志均通过"
}

internal suspend fun Store.testTargets(source:Script, address:StepAddress, vision:Vision,
                                       progress:suspend (Int,Int)->Unit = { _,_ -> }):TargetPlan =
    withContext(Dispatchers.Default) {
        val model=if (vision.useEmbedding) vision.retrieval else null
        fun vector(script:Script,target:Step):com.konpaku.autoapp.vision.SearchVector? {
            if (model==null || target.image.isEmpty()) return null
            val path=file(script,target.image)
            val size=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(path.path,size)
            if (size.outWidth !in 8..768 || size.outHeight !in 8..768 || path.length() !in 1..4_194_304L) return null
            val image=BitmapFactory.decodeFile(path.path) ?: return null
            return try { model.encode(image)?.let { vision.searchDescriptor(image,it) } }
            finally { image.recycle() }
        }
        val key by lazy { vector(source,address.step(source)) }
        val plan=findTargets(source,address) { target,button ->
            ensureActive()
            val query=key
            val other=if (query!=null) vector(target,button) else null
            query!=null && other!=null && (query.similarity(other) ?: 0f)>=.93f
        }
        if (plan.uses.none { it.proposal!=null }) return@withContext plan
        val drafts=plan.aliases.entries.associate { (path,alias) ->
            val asset=file(source,path)
            require(asset.length() in 1L..4_194_304L) { "来源模板过大或缺失" }
            alias to asset.readBytes()
        }
        replayButton(source,address,address.step(source),vision,emptyMap())
        val rows=plan.uses.mapIndexed { i,row ->
            ensureActive()
            val candidate=row.proposal
            val updated=if (candidate==null) row else try {
                val proof=replayButton(row.script,row.at,candidate,vision,drafts)
                row.copy(note=proof,passed=true)
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) { row.copy(note=e.message?.take(90) ?: "离线验证失败") }
            progress(i+1,plan.uses.size)
            updated
        }
        plan.copy(uses=rows)
    }

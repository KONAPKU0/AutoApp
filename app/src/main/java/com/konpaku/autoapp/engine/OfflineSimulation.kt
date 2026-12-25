package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.resultFrames
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.LineCache
import com.konpaku.autoapp.vision.Vision
import java.security.MessageDigest
import kotlin.math.abs
import kotlinx.coroutines.*

/** Isolated from Player and IGameDevice. Keep only verdicts, never screenshots or extracted OCR lines. */
internal class OfflineSimulation(
    private val script: Script,
    private val store: Store,
    private val vision: Vision,
    private val records: List<TaskRecord> = emptyList(),
    private val section: TrialSection? = null,
) {
    private val cache = LineCache()
    private val matcher = FrameMatcher(script,store,vision,cache, scripted = true)

    suspend fun run(progress: suspend (Int,Int,SimulationRow) -> Unit = { _,_,_ -> }): SimulationReport =
        withContext(Dispatchers.Default) {
            try {
                ensureActive()
                val positions = script.simulationPositions().filter { section?.allows(it.root) != false }
                val similar = script.neighbours(positions,store,if (vision.useEmbedding) vision.retrieval else null,vision)
                val audit = script.audit { runCatching { store.file(script,it).length() > 0L }.getOrDefault(false) }
                val warnings = audit.issues.filter { it.index < 0 || section?.allows(it.index) != false }.map {
                    (if (it.index >= 0) "第 ${it.index+1} 步 · " else "") + it.reason
                }
                val history = SimulationHistory(script,store,records)
                val stats = Stability(store,script,0)
                val rows = mutableListOf<SimulationRow>()
                for (address in positions) {
                    ensureActive()
                    val row = try {
                        inspect(address,history,stats)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { SimulationRow(address,failed("素材或配置无法读取，请补拍或检查历史版本")) }
                    ensureActive()
                    val enriched = similar[address]?.let { row.copy(notes=row.notes+it) } ?: row
                    rows += enriched
                    progress(rows.size,positions.size,enriched)
                }
                ensureActive()
                SimulationReport(rows,warnings,runCatching { store.assist(script.game).ready }.getOrDefault(false))
            } finally { cache.clear() }
        }

    /** One image must satisfy both the previous exit and the next entry. This never proves a live path. */
    suspend fun handoff(next: Script): String = withContext(Dispatchers.Default) {
        val receiver = OfflineSimulation(next,store,vision)
        try {
            val end = script.steps.indexOfLast { it.enabled }
            val start = next.steps.indexOfFirst { it.enabled }
            val last = script.steps[end]
            val first = next.steps[start]
            if (!first.possibleStart() || first.pageRoutes.isNotEmpty())
                return@withContext "未验证 · 下一项缺少可独立匹配的入口"
            val wait = last.kind == Kind.WAIT_TEXT || last.kind == Kind.WAIT_IMAGE
            val exit = last.resultMarker(null)?.takeIf { last.verifyResult }
            if (!wait && exit == null) return@withContext "未验证 · 上一项没有明确的终点条件"
            val replay = store.replayEvidence.read(script,StepAddress(end),exit)
            val photo = if (wait) last.before.ifBlank {
                script.steps.getOrNull(end-1)?.takeIf { it.enabled && !it.breakAfter && it.kind.isTap() }?.after.orEmpty()
            } else last.after
            val bytes = (if (wait) replay?.target else replay?.result) ?: photo.takeIf { it.isNotBlank() }?.let {
                SimulationSample("",SampleKind.RESULT,store.file(script,it)).bytes()
            }
            val image = bytes?.let(::decode) ?: return@withContext "未验证 · 缺少可用的终点样图"
            try {
                val prior = probe(image) { lines ->
                    if (wait) checkTarget(last,null,image,lines) else checkResult(last,requireNotNull(exit),image,lines)
                }
                if (prior.status != SimulationStatus.MATCH) return@withContext "未验证 · 上一项终点未命中"
                val marker = first.resultMarker(next.steps.getOrNull(start+1))?.takeIf { first.verifyResult }
                val arrival = receiver.probe(image) { receiver.checkTarget(first,marker,image,it) }
                if (arrival.status == SimulationStatus.MATCH) "样图衔接命中 · " + arrival.detail
                else "未验证 · 下一项" + arrival.detail
            } finally { image.recycle() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "未验证 · 请检查素材和配置" }
        finally { cache.clear();receiver.cache.clear() }
    }

    private suspend fun inspect(address: StepAddress, history: SimulationHistory, stats: Stability): SimulationRow {
        val group = address.block(script)
        val i = address.index
        val step = group.steps[i]
        if (step.pageRoutes.isNotEmpty()) return crossCheck(address,step)
        if (step.kind == Kind.LOOP || step.kind == Kind.STOP) {
            val text = if (step.kind == Kind.LOOP) "计划循环 ${step.count} 次，可在路径推演里查看各轮。截图不重复计分" else "到此停止，其余步骤单独检查"
            return SimulationRow(address,SimulationProbe(SimulationStatus.CONTROL,text))
        }
        val routed = address.parent?.step(script)?.pageRoutes?.isNotEmpty() == true
        val previous = group.steps.getOrNull(i-1).takeUnless { routed }
        val waiting = step.kind == Kind.WAIT_TEXT || step.kind == Kind.WAIT_IMAGE
        val before = step.before.ifBlank {
            previous?.takeIf { waiting && it.enabled && !it.breakAfter && it.kind.isTap() }?.after.orEmpty()
        }
        val frames = if (routed) resultFrames(group.copy(steps=listOf(step)),0) else resultFrames(group,i)
        val after = frames.firstOrNull()
        val marker = step.resultMarker(group.steps.getOrNull(i+1).takeUnless { routed })?.takeIf { step.verifyResult }
        val track = stats.track(step)
        val seen = mutableSetOf<List<Byte>>()
        val digest = MessageDigest.getInstance("SHA-256")
        fun fingerprint(bytes: ByteArray) = digest.digest(bytes).toList()
        fun load(name: String): ByteArray? = name.takeIf { it.isNotBlank() }?.let {
            SimulationSample("",SampleKind.TARGET,store.file(script,it)).bytes()
        }
        val runtime by lazy(LazyThreadSafetyMode.NONE) { store.replayEvidence.read(script,address,marker) }
        // A missing primary can be replaced. A present but failing frame keeps its verdict.
        val missingBefore = before.isBlank() || !store.file(script,before).isFile
        val missingAfter = after == null || after.first.isBlank() || !store.file(script,after.first).isFile
        val beforeBytes = if (missingBefore) runtime?.target else load(before)
        val original = beforeBytes?.let { seen += fingerprint(it); decode(it) }
        var from:Scene? = null
        var to:Scene? = null
        try {
            val target = when {
                before.isBlank() && original==null -> review("缺少目标画面，请补拍")
                original == null -> failed("目标画面损坏、过大或分辨率不符")
                else -> probe(original) { lines ->
                    from = script.game.scene(lines)
                    checkTarget(step,marker,original,lines)
                }.let { if (missingBefore) it.copy(detail="实跑留样 · "+it.detail) else it }
            }
            val finish = when {
                !step.kind.isTap() || target.status == SimulationStatus.SKIP -> null
                !step.verifyResult -> review("已关闭完成检查")
                marker == null -> review("未设置完成条件")
                after == null && runtime?.result==null -> review("没有操作后画面，请补拍")
                else -> {
                    val data = if (missingAfter) runtime?.result else load(requireNotNull(after).first)
                    val image = data?.let { seen += fingerprint(it); decode(it) }
                    if (image == null) failed("结果画面损坏、过大或分辨率不符")
                    else try {
                        val result = probe(image) { lines ->
                            to = script.game.scene(lines)
                            checkResult(step,marker,image,lines)
                        }
                        val title = if (missingAfter) "实跑留样" else requireNotNull(after).second
                        result.copy(detail = title + " · " + result.detail)
                    } finally { image.recycle() }
                }
            }
            val notes = step.simulationNotes(track).toMutableList()
            if (missingBefore && original != null || missingAfter && finish?.detail?.startsWith("实跑留样") == true)
                notes += "以已验证的实跑留样补查缺图，不计作额外独立样本"
            // Never add a successful cached run to the historical denominator or overwrite a failure.
            if (!missingBefore && target.status in setOf(SimulationStatus.FAILED,SimulationStatus.CHECK)) {
                runtime?.target?.let(::decode)?.let { image ->
                    try {
                        if (probe(image) { checkTarget(step,marker,image,it) }.status==SimulationStatus.MATCH)
                            notes += "实跑留样能匹配目标，录制画面可能已过期。保留原检查结果"
                    } finally { image.recycle() }
                }
            }
            if (!missingAfter && marker!=null && finish!=null && finish.status!=SimulationStatus.MATCH) {
                runtime?.result?.let(::decode)?.let { image ->
                    try {
                        if (probe(image) { checkResult(step,marker,image,it) }.status==SimulationStatus.MATCH)
                            notes += "实跑留样能匹配完成条件，原结果图可能已过期。保留原检查结果"
                    } finally { image.recycle() }
                }
            }
            // A loading frame may have been chosen as the result. Offer a specific captured
            // alternative, without promoting a broken primary result or changing its script.
            if (marker != null && finish != null && finish.status != SimulationStatus.MATCH) {
                for ((name,label) in frames.drop(1).take(3)) {
                    currentCoroutineContext().ensureActive()
                    val data = load(name) ?: continue
                    if (!seen.add(fingerprint(data))) continue
                    val image = decode(data) ?: continue
                    try {
                        val check = probe(image) { lines -> checkResult(step,marker,image,lines) }
                        if (check.status == SimulationStatus.MATCH) {
                            notes += "「$label」能命中完成条件，可在步骤编辑中核对这张画面"
                            break
                        }
                    } finally { image.recycle() }
                }
            }
            val witnesses = mutableListOf<TestedFrame>()
            val box = step.templateBox ?: Region(step.x-32,step.y-32,step.x+32,step.y+32)
            for (sample in history.samples(address)) {
                currentCoroutineContext().ensureActive()
                val incident = sample.kind == SampleKind.INCIDENT
                val bytes = runCatching { sample.bytes() }.getOrNull() ?: continue
                if (!seen.add(fingerprint(bytes))) {
                    if (incident) witnesses += TestedFrame(sample.source,review("与已有画面重复，未重复计分"),true)
                    continue
                }
                val image = decode(bytes) ?: continue
                try {
                    if (sample.kind == SampleKind.TARGET && (original == null || original.sameAs(image) ||
                        !sameIconPage(original,image,box))) continue
                    if (sample.kind == SampleKind.RESULT && (marker == null || target.status == SimulationStatus.SKIP)) continue
                    val trial = probe(image) { lines ->
                        when (sample.kind) {
                            SampleKind.INCIDENT -> checkIncident(step,marker,image,lines)
                            SampleKind.RESULT -> checkResult(step,requireNotNull(marker),image,lines)
                            SampleKind.TARGET -> {
                                val observation = checkTarget(step,marker,image,lines)
                                if (step.kind == Kind.IF && observation.side != null && observation.side != target.side)
                                    review("命中另一分支，请核对条件") else observation
                            }
                        }
                    }
                    witnesses += TestedFrame(sample.source,trial,incident)
                } finally { image.recycle() }
            }
            if (step.before.isBlank() && !missingBefore) notes += "借用上一步的结果截图"
            if (step.kind == Kind.IF) notes += "两侧子步骤分别检查，不据此推断实际执行路径"
            if (step.kind.isTap() && to==null && after!=null && finish?.status==SimulationStatus.CHECK && marker==null) {
                load(after.first)?.let(::decode)?.let { image ->
                    try { probe(image) { lines -> to=script.game.scene(lines); finish } }
                    finally { image.recycle() }
                }
            }
            return SimulationRow(address,target,finish,witnesses,notes,track.unstable || step.lostJump,from,to)
        } finally { original?.recycle() }
    }

    private suspend fun crossCheck(address: StepAddress, branch: Step): SimulationRow {
        branch.checkPageRoutes()
        val notes = mutableListOf<String>()
        var correct = 0
        var conflicts = 0
        val missing = branch.yes.filter { store.file(script,it.image).length() <= 0L }
        if (missing.isNotEmpty()) return SimulationRow(address,review(
            "缺少页面标志，无法交叉核对 · " + missing.joinToString("、") { it.name }))
        for ((i, marker) in branch.yes.withIndex()) {
            currentCoroutineContext().ensureActive()
            val sample = store.pageExample(script,branch,i)
            val image = sample?.bytes()?.let { decode(it) }
            val verdict = if (sample == null) review("没有独立样图，请在页面库保存模拟样图")
            else if (image == null) review("样图不可读或尺寸不符，请重新保存")
            else try {
                probe(image) { lines ->
                    branch.classifyPageSample(i) { rule -> matcher.find(rule,image,lines) != null }
                }
            } finally { image.recycle() }
            if (verdict.status == SimulationStatus.MATCH) correct++
            if (verdict.status == SimulationStatus.FAILED) conflicts++
            notes += "「${marker.name}」· " + (sample?.source?.plus(" · ") ?: "") + verdict.detail
        }
        val status = when {
            conflicts > 0 -> SimulationStatus.FAILED
            correct < branch.yes.size -> SimulationStatus.CHECK
            else -> SimulationStatus.CONTROL
        }
        return SimulationRow(address,SimulationProbe(status,
            "交叉核对 · ${correct}/${branch.yes.size} 页唯一命中。实机仍需两帧确认。"),notes=notes)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if (bounds.outWidth != script.game.width || bounds.outHeight != script.game.height ||
            bounds.outWidth.toLong() * bounds.outHeight !in 1..10_000_000L) return null
        return BitmapFactory.decodeByteArray(bytes,0,bytes.size)
    }

    private suspend inline fun probe(image: Bitmap, block: (List<Label>) -> SimulationProbe): SimulationProbe {
        currentCoroutineContext().ensureActive()
        return try {
            val lines = matcher.read(image)
            currentCoroutineContext().ensureActive()
            if (lines.any { it.score >= .70f && isLoadingLabel(it.text) }) review("仍在加载，请改用稳定画面")
            else block(lines)
        } catch (e: CancellationException) { throw e }
        catch (_: ManualScreen) { review("需要人工处理的画面，已停止分析此帧") }
        catch (e: IllegalStateException) { failed(e.message?.take(120) ?: "匹配异常") }
        catch (_: Exception) { failed("请检查目标模板和画面素材") }
    }

    private fun checkTarget(step: Step, marker: Outcome?, image: Bitmap, lines: List<Label>): SimulationProbe {
        if (step.numberRule?.source?.isNotEmpty() == true)
            return review("变量取自实际运行的前序步骤，请在数值编辑中输入示例值试算")
        val hit = matcher.find(step,image,lines)
        val evidence = confidence()
        val rejected = matcher.vetoed
        hit?.reading?.let {
            val verdict = when {
                step.numberRule?.use == com.konpaku.autoapp.data.NumberUse.SAVE -> "保存变量"
                !it.yes -> "走否则分支"
                it.rounds > 1 -> "执行 ${it.rounds} 次"
                else -> "条件成立"
            }
            return SimulationProbe(SimulationStatus.MATCH, "数值 ${it.raw} → ${it.value} · $verdict", it.yes)
        }
        if (step.kind == Kind.IF && hit != null)
            return SimulationProbe(SimulationStatus.MATCH,if (hit.positive) "命中匹配分支" else "命中否则分支",hit.positive)
        if (hit?.positive == false) return SimulationProbe(SimulationStatus.SKIP,"只命中跳过条件，未验证点击")
        if (marker != null && matcher.arrived(marker,image,lines,beforeTap=true)) {
            return if (matcher.vetoed) failed("点击前完成标志存在视觉冲突，请核对反例")
            else failed("点击前已命中完成条件，请改用点击后才出现的标志")
        }
        if (hit == null) return when {
            rejected -> failed("目标存在视觉冲突，请核对模板和反例")
            step.onTimeout.skips -> review("目标未出现，单帧不能证明超时或跳过")
            else -> failed("未命中目标$evidence")
        }
        if (hit.approval) return review("涉及确认操作，请人工核实")
        if (step.kind in setOf(Kind.SWIPE,Kind.TRACE,Kind.LONG_PRESS))
            return review("起始画面一致，离线无法验证手势效果")
        if (step.kind.isTap() && (abs(hit.x-step.x)>24 || abs(hit.y-step.y)>24))
            return review("距录制位置超过 24 像素，请核对重复目标")
        return SimulationProbe(SimulationStatus.MATCH,"目标命中$evidence")
    }

    private fun checkResult(step: Step, marker: Outcome, image: Bitmap, lines: List<Label>): SimulationProbe {
        val arrived = if (step.modeChange()) matcher.find(step,image,lines)?.positive == false
            else matcher.arrived(marker,image,lines)
        return when {
            arrived -> SimulationProbe(SimulationStatus.MATCH,"完成条件命中" + confidence())
            matcher.vetoed -> failed("完成条件存在视觉冲突")
            else -> failed("完成条件未命中，请换帧或编辑条件")
        }
    }

    private fun checkIncident(step: Step, marker: Outcome?, image: Bitmap, lines: List<Label>): SimulationProbe {
        val hit = matcher.find(step,image,lines)
        val arrived = if (step.modeChange()) hit?.positive == false else marker != null && matcher.arrived(marker,image,lines)
        return review(when {
            hit?.positive == true && arrived -> "目标和完成条件同时命中，请排查误判"
            hit?.positive == true -> "当前规则能找到目标，仍需确认当时操作阶段"
            hit != null -> if (step.kind == Kind.IF) "命中否则分支" else "命中跳过条件"
            arrived -> "只命中完成条件，请核对当时是否已操作"
            else -> "当前规则仍未命中，可能停在其他页面"
        })
    }

    private fun confidence(): String {
        val match = matcher.evidence ?: matcher.testedImage ?: return ""
        val type = if (match.text.isBlank()) "图片" else "文字"
        return " · $type ${(match.score.coerceIn(0f,1f)*100).toInt()}%"
    }
    private fun failed(message: String) = SimulationProbe(SimulationStatus.FAILED,message)
    private fun review(message: String) = SimulationProbe(SimulationStatus.CHECK,message)
}

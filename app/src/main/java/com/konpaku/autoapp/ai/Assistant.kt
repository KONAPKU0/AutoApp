package com.konpaku.autoapp.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Base64
import android.util.Log
import com.konpaku.autoapp.BuildConfig
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.data.storedAdvice
import com.konpaku.autoapp.data.withAdvice
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.normalized
import com.konpaku.autoapp.engine.LoopIntent
import com.konpaku.autoapp.engine.RecordedSeries
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.resultFrames
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

/** Blocking API for post-recording analysis, explicit diagnostics and connection checks. */
class Assistant(context: Context) {
    private val credential = Credential(context.applicationContext)
    private val probe = ConnectionCheck()
    internal val checkStatus = probe.status
    val enabled get() = credential.enabled
    private val settings = context.getSharedPreferences("assistant",Context.MODE_PRIVATE)
    @Volatile internal var options: AssistOptions = runCatching {
        Json.decodeFromString<AssistOptions>(settings.getString("options","{}") ?: "{}")
    }.getOrElse { AssistOptions() }
        private set
    val postEnabled get() = enabled && options.allowPost
    val diagnosticEnabled get() = enabled && options.allowDiagnosis
    internal val canExplainLoop get() = enabled && options.cloud && options.words && options.matching

    /** Triggered only from the preview's analysis button. Never called by the player. */
    internal fun explainLoop(series: RecordedSeries): LoopIntent {
        val config = options
        check(canExplainLoop)
        val content = send(loopPayload(series, config), credential.load())
        check(config == options && canExplainLoop)
        return parseLoopIntent(content)
    }
    internal fun updateOptions(value: AssistOptions) {
        settings.edit().putString("options", Json.encodeToString(value)).apply()
        options = value
    }
    fun adviceFor(step: Step): String = step.storedAdvice()
    fun adviceFor(script: Script, index: Int): String = script.steps.getOrNull(index)?.storedAdvice().orEmpty()

    internal fun diagnose(info: Diagnosis, pattern: FailurePattern? = null): Advice {
        require(diagnosticEnabled && info.canSend)
        return info.parse(send(info.payload(pattern), credential.load()))
    }

    fun configure(key: String) {
        credential.save(key)
        if (key.isEmpty()) updateOptions(options.copy(cloud = false))
        probe.reset()
    }


    // No Store, device, screenshots, or OCR here. Exercise the same request and validation path
    // with an ephemeral, synthetic button and discard the returned suggestion.
    internal fun testConnection() {
        val result = probe.run(enabled) {
            val label = Suggestions.label("每日任务")
            require(label.isNotBlank())
            val step = Step("点击每日任务", Kind.TAP_TEXT, text = label, image = "sample.png",
                outcome = Outcome(text = "领取奖励"))
            val local = Script(Game("test.local", "示例"), "示例", listOf(step))
            val sample = Bitmap.createBitmap(176, 64, Bitmap.Config.ARGB_8888)
            val image = try {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 28f
                    textAlign = Paint.Align.CENTER
                }
                Canvas(sample).apply {
                    drawColor(Color.rgb(18, 93, 72))
                    drawText(label, 88f, 32f - (paint.ascent() + paint.descent()) / 2f, paint)
                }
                encode(sample)
            } finally {
                sample.recycle()
            }
            suggest(local, listOf(PostButton(0,label,step.timeoutMs,true,true,
                listOf("领取奖励"),image)), AssistOptions(cloud=true),mutableMapOf())
        }
        // Static status strings and elapsed time only, never network content or user data.
        if (BuildConfig.DEBUG && result != null) Log.i("AutoApp.AI", result.display)
    }

    /** Only post-recording analysis reaches this method. No networking in the capture path. */
    fun optimize(local: Script, store: Store, vision: Vision): Script {
        val config = options
        if (!enabled || !config.allowPost) return local
        val notes = mutableMapOf<Int, String>()
        var output = local
        val batchSize = if (config.full) 2 else 6
        var current = config
        for (indices in local.steps.indices.chunked(batchSize)) {
            if (!enabled || options != config) return local
            val buttons = indices.mapNotNull { i ->
                val step = local.steps[i]
                if (step.manual || step.reviewHint != null || step.onTimeout != TimeoutAction.INHERIT || !step.enabled ||
                    step.kind !in setOf(Kind.TAP_TEXT, Kind.TAP_IMAGE) ||
                    step.before.isBlank()) return@mapNotNull null
                val frame = BitmapFactory.decodeFile(store.file(local, step.before).path)
                    ?: return@mapNotNull null
                try {
                    if (frame.width != local.game.width || frame.height != local.game.height) null
                    else button(i, step, frame, vision, local, store, current)
                } finally { frame.recycle() }
            }
            if (buttons.isEmpty()) continue
            if (!enabled || options != config) return local
            try {
                output = suggest(output, buttons, current, notes)
            } catch (e: DeepSeekHttpError) {
                // Some endpoints support only text. Never retry on auth, network or billing errors.
                if (e.code !in setOf(400,422) || !current.words || !(current.crops || current.full) ||
                    !enabled || options != config) throw e
                current = current.copy(crops = false, full = false)
                val words = buttons.filter { it.usable(current) }
                if (words.isNotEmpty()) output = suggest(output, words, current, notes)
            }
        }
        if (options != config || !enabled) return local
        return output.withAdvice(notes)
    }

    private fun suggest(local: Script, buttons: List<PostButton>, config: AssistOptions,
        notes: MutableMap<Int, String>): Script {
        val content = send(postPayload(buttons, config), credential.load())
        return try {
            Suggestions.apply(local, buttons.map { it.id }.toSet(), content, config,
                buttons.associate { it.id to it.results }) { id, explanation -> notes[id] = explanation }
        } catch (_: Exception) {
            throw InvalidSuggestion()
        }
    }

    private fun encode(bitmap: Bitmap, full: Boolean = false): String {
        val bytes = ByteArrayOutputStream()
        val type = if (full) "jpeg" else "png"
        check(bitmap.compress(if (full) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG,
            if (full) 82 else 100, bytes))
        return "data:image/$type;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun button(index: Int, step: Step, frame: Bitmap, vision: Vision,
        script: Script, store: Store, config: AssistOptions): PostButton? {
        val lines = vision.read(frame)
        if (lines.isEmpty() || Suggestions.privateScreen(lines.map { it.text }) ||
            Suggestions.privateScreen(listOf(step.text))) return null
        val safe = Suggestions.gameLabel(step.text)
        val words = if (config.words) safe else ""
        val crop = if (config.crops) {
            val rect = lines.filter { it.score >= .7f && it.box.contains(step.x, step.y) &&
                it.box.width() in 4..340 && it.box.height() in 4..120 }.minByOrNull { it.box.width() * it.box.height() }?.box
            val bounds = rect ?: Rect(step.x - 68,step.y - 36,step.x + 68,step.y + 36)
            val clipped = Rect(bounds)
            if (!clipped.intersect(0,0,frame.width,frame.height)) return null
            val tile = Bitmap.createBitmap(frame,clipped.left,clipped.top,clipped.width(),clipped.height())
            try {
                // Never send the entire frame through a switch marked as a local crop.
                if (tile.width * tile.height >= frame.width * frame.height / 2) "" else encode(tile)
            } finally { if (tile !== frame) tile.recycle() }
        } else ""
        val full = if (config.full) encode(frame, full=true) else ""
        val results = if (config.results && config.words && step.verifyResult) {
            val file = resultFrames(script,index).firstOrNull()?.first
            val destination = file?.let { BitmapFactory.decodeFile(store.file(script,it).path) }
            if (destination != null) try {
                val after = vision.read(destination).map { it.text }
                if (Suggestions.privateScreen(after) || after.any(::isLoadingLabel)) emptyList()
                else {
                    val previous = lines.map { normalized(it.text) }.toSet()
                    val newWords = after.map(Suggestions::gameLabel).filter {
                        OutcomeExtractor.usefulLabel(it) && normalized(it) !in previous
                    }.distinct()
                    val known = step.outcome?.text
                    newWords.sortedByDescending { it == known }.take(5)
                }
            } finally { destination.recycle() } else emptyList()
        } else emptyList()
        return PostButton(index,words,step.timeoutMs,safe.isNotEmpty(),step.image.isNotBlank(),results,crop,full)
            .takeIf { it.usable(config) }
    }

    private fun send(payload: JsonElement, key: String): String {
        val bytes = payload.toString().toByteArray()
        val body = object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            // Also disallow HTTP follow-up resubmissions such as a 503 with Retry-After: 0.
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }
        val request = Request.Builder()
            .url("https://api.deepseek.com/chat/completions")
            .header("Authorization", "Bearer $key")
            .post(body)
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw DeepSeekHttpError(response.code)
            val source = response.body?.source() ?: throw InvalidSuggestion()
            if (source.request(256L * 1024 + 1)) throw InvalidSuggestion()
            completionText(source.readUtf8())
        }
    }

    private companion object {
        val client by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(40, TimeUnit.SECONDS)
                .callTimeout(50, TimeUnit.SECONDS)
                .build()
        }
    }
}

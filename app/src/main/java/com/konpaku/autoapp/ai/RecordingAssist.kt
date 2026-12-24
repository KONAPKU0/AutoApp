package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.withAdvice
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** A single recording pass. Cache validated decisions per normalized button rather than
 * caching a batch reply with positional IDs. Revalidate against this script before applying. */
internal class RecordingAssist(
    private val game: Game,
    private val options: AssistOptions,
    private val ledger: RecordingLedger,
    private val request: (JsonElement) -> String,
) {
    private val notes = mutableMapOf<Int, String>()
    private val labels = mutableMapOf<Int, String>()
    private val seen = mutableMapOf<String, Suggestion>()
    var limited = false
        private set

    fun batch(local: Script, buttons: List<PostButton>, config: AssistOptions = options): Script {
        require(game == local.game)
        if (options.allowSequence) buttons.forEach { labels[it.id] = it.label }
        // Bind a successful text fallback to the original input too, so reanalysis doesn't
        // pay for another rejected image request. Serialization still obeys the narrower config.
        val grouped = buttons.groupBy { cacheKey(game, options, postPayload(listOf(it.copy(id = 0)), options)) }
        if (options.reuse) {
            ledger.lookup(grouped.keys - seen.keys).forEach { (k, value) ->
                seen[k] = Json.decodeFromString<Suggestion>(value)
            }
        }
        val missing = grouped.filterKeys { it !in seen }.mapValues { it.value.first() }
        if (missing.isNotEmpty() && !limited) {
            val representatives = missing.values.toList()
            val content = try { request(postPayload(representatives, config)) }
            catch (_: RequestLimit) { limited = true; null }
            if (content != null) {
                val keys = missing.entries.associate { it.value.id to it.key }
                val reply = Json.decodeFromString<Reply>(content)
                require(reply.suggestions.size == keys.size)
                Suggestions.apply(local, keys.keys, content, config, representatives.associate { it.id to it.results })
                val checked = reply.suggestions.associate { keys.getValue(it.id) to it.copy(id = 0) }
                seen += checked
                if (options.reuse) ledger.remember(checked.mapValues { Json.encodeToString(it.value) })
            }
        }
        val applied = grouped.flatMap { (key, matches) ->
            val answer = seen[key] ?: return@flatMap emptyList()
            matches.map { answer.copy(id = it.id) }
        }
        if (applied.isEmpty()) return local
        return Suggestions.apply(local, buttons.map { it.id }.toSet(), Json.encodeToString(Reply(applied)),
            config, buttons.associate { it.id to it.results }) { i, message -> notes[i] = message }
    }

    fun finish(local: Script): Script {
        // Independent optional pass. Never discard valid per-button results on network or schema errors.
        val route = RecordingIntent.prepare(local, labels, options)
        if (route != null) try {
            val hints = classify(route.payload, route::parse)
            for ((i, hint) in hints) {
                val old = notes[i].orEmpty()
                notes[i] = if (old.isNotEmpty() && hint.length + old.length <= 253) "$hint · $old" else hint
            }
        } catch (_: RequestLimit) {
            limited = true
        } catch (_: Exception) {
            // Retain the offline plan and validated button annotations.
        }
        return local.withAdvice(notes)
    }

    fun <T> classify(payload: JsonElement, parse: (String) -> T): T {
        val key = cacheKey(game, options, payload)
        if (options.reuse) ledger.lookup(setOf(key))[key]?.let { return parse(it) }
        if (limited) throw RequestLimit()
        val content = request(payload)
        val checked = parse(content)
        if (options.reuse) ledger.remember(mapOf(key to content))
        return checked
    }
}

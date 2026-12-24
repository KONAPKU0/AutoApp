package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Game
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal class RequestLimit : IllegalStateException()

@Serializable
internal data class RecordingUsage(
    val day: Long,
    val requests: Int = 0,
    val tokens: Long = 0L,
    val hits: Int = 0,
    val entries: Int = 0,
)

/** Hash only what the service sees, plus the local game namespace and feature flags.
 * In particular neither step indices nor adjacent steps participate in the button key. */
internal fun cacheKey(game: Game, options: AssistOptions, payload: JsonElement): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val prefix = listOf("v1", game.pkg, game.width, game.height, game.dpi, options.words, options.crops,
        options.full, options.titles, options.translation, options.matching, options.results).joinToString("|")
    digest.update(prefix.toByteArray())
    return digest.digest(payload.toString().toByteArray()).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
}

/** One writer per app. Persist a reservation before EVERY HTTP attempt, including fallback
 * and connection checks. Clearing suggestions cannot replenish today's budget. */
internal class RecordingLedger(private val file: File, private val today: () -> Long = { LocalDate.now().toEpochDay() }) {
    @Serializable private data class Ledger(val usage: RecordingUsage, val cache: Map<String, String> = emptyMap())
    private var broken = false
    private var ledger = try {
        if (!file.exists()) Ledger(RecordingUsage(today()))
        else Json.decodeFromString<Ledger>(file.readText()).also {
            require(it.usage.requests in 0..100 && it.cache.size <= 128)
        }
    } catch (_: Exception) {
        broken = true
        Ledger(RecordingUsage(today(), requests = 100))
    }
    private val status = MutableStateFlow(ledger.usage)
    val usage = status.asStateFlow()

    private fun save(state: Ledger) {
        val temp = File(file.parentFile, file.name + ".pending")
        val next = state.copy(usage = state.usage.copy(entries = state.cache.size))
        temp.outputStream().use {
            it.write(Json.encodeToString(next).toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        ledger = next
        status.value = next.usage
    }

    @Synchronized fun refresh() {
        val day = today()
        if (day > ledger.usage.day) {
            save(ledger.copy(usage = RecordingUsage(day)))
            broken = false
        }
    }

    @Synchronized fun reserve(limit: Int): Long {
        try {
            refresh()
            val row = ledger.usage
            if (broken || row.requests >= limit.coerceIn(0, 100)) throw RequestLimit()
            save(ledger.copy(usage = row.copy(requests = row.requests + 1)))
            return row.day
        } catch (_: Exception) { throw RequestLimit() }
    }

    @Synchronized fun account(day: Long, body: String) {
        val row = ledger.usage
        if (row.day != day) return
        val n = Json.parseToJsonElement(body).jsonObject["usage"]?.jsonObject
            ?.get("total_tokens")?.jsonPrimitive?.longOrNull ?: return
        if (n in 1..100_000_000L) save(ledger.copy(usage = row.copy(tokens = row.tokens + n)))
    }

    @Synchronized fun lookup(keys: Set<String>): Map<String, String> {
        refresh()
        val found = ledger.cache.filterKeys { it in keys }
        val row = ledger.usage
        if (found.isNotEmpty()) save(ledger.copy(usage = row.copy(hits = row.hits + found.size)))
        return found
    }

    @Synchronized fun remember(values: Map<String, String>) {
        if (values.isEmpty()) return
        val current = ledger.cache + values.filterValues { it.length <= 1600 }
        save(ledger.copy(cache = current.entries.toList().takeLast(128).associate { it.key to it.value }))
    }

    @Synchronized fun clear() = save(ledger.copy(cache = emptyMap()))
}

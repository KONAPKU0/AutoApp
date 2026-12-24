package com.konpaku.autoapp.data

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A private overlay, never part of script.json, revisions, an export or the general
 * calibration cache. An entry with no mask blocks this exact step until explicit reset. */
@Serializable
internal data class MaskTrialRecord(
    val index: Int,
    val key: String,
    val title: String,
    val token: String,
    val successes: Int = 0,
    val mask: Enhancement? = null,
    val revoked: Boolean = false,
)

internal fun Enhancement.isTrialMask(): Boolean = weighted && mask.isNotEmpty() &&
    listOf(edges,iconGray,iconContrast).count { it } <= 1 &&
    this == Enhancement(mask=mask,weighted=true,edges=edges,iconGray=iconGray,iconContrast=iconContrast)

private const val MAX_TRIALS = 64
private const val MAX_LOG_BYTES = 512 * 1024

internal fun Store.maskTrials(script: Script): List<MaskTrialRecord> = synchronized(this) {
    val log = trialLog(script)
    if (!log.exists()) return@synchronized emptyList()
    require(log.length() in 1..MAX_LOG_BYTES.toLong())
    Json.decodeFromString<List<MaskTrialRecord>>(log.readText()).also { rows ->
        require(rows.size <= MAX_TRIALS && rows.distinctBy { it.index }.size == rows.size)
    }
}

private fun Store.writeTrials(script: Script, rows: List<MaskTrialRecord>) {
    val bytes = Json.encodeToString(rows).toByteArray()
    require(rows.size <= MAX_TRIALS && bytes.size <= MAX_LOG_BYTES)
    saveTrialLog(script,bytes)
}

/** A replacement asset with the same name and dimensions must not inherit a trial. */
internal fun Store.maskTrialKey(script: Script, index: Int, version: Long): String {
    val step = script.steps[index]
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update("${script.id}:$index:$version:".toByteArray())
    hash.update(Json.encodeToString(script.game).toByteArray())
    hash.update(Json.encodeToString(step).toByteArray())
    val buffer = ByteArray(16 * 1024)
    for (name in listOf(step.image, step.before, step.after, step.outcome?.image.orEmpty()).filter { it.isNotBlank() }) {
        val file = file(script,name)
        require(file.isFile && file.length() in 1..12L*1024*1024)
        hash.update("|${file.length()}|".toByteArray())
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer,0,n)
            }
        }
    }
    return hash.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
}

/** Consume a cached mask BEFORE attempting to use it. Process death, pause, cancellation,
 * a result timeout or a mismatched game page then needs no cleanup to revert to the script. */
internal fun Store.reserveMaskTrial(
    script: Script, index: Int, key: String, previous: MaskTrialRecord?,
): MaskTrialRecord? = synchronized(this) {
    val rows = maskTrials(script)
    val entry = rows.singleOrNull { it.index == index && it.key == key }
    if (previous != entry || entry != null && (entry.revoked || entry.mask?.isTrialMask() != true))
        return@synchronized null
    val pending = MaskTrialRecord(index,key,script.steps[index].name.take(80),UUID.randomUUID().toString(),
        successes = entry?.successes ?: 0)
    writeTrials(script,rows.filterNot { it.index == index } + pending)
    pending
}

internal fun Store.confirmMaskTrial(script: Script, pending: MaskTrialRecord, mask: Enhancement): Boolean =
    synchronized(this) {
        val rows = maskTrials(script)
        if (pending.revoked || pending.mask != null || pending !in rows || !mask.isTrialMask())
            return@synchronized false
        val verified = pending.copy(mask=mask,successes=(pending.successes + 1).coerceAtMost(9999))
        writeTrials(script,rows - pending + verified)
        true
    }

/** Undo never restores a failed mask. Re-enable only permits an entirely new trial. */
internal fun Store.changeMaskTrial(script: Script, expected: MaskTrialRecord): Boolean = synchronized(this) {
    val rows = maskTrials(script)
    if (expected !in rows) return@synchronized false
    val others = rows - expected
    writeTrials(script, if (expected.mask == null) others else others + expected.copy(mask=null,revoked=true))
    true
}

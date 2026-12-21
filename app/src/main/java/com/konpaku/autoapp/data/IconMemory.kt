package com.konpaku.autoapp.data

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Calibration is private to this installation. Never reference these files from a script or ZIP. */
private const val MAX_BYTES = 12L * 1024 * 1024
private const val MAX_FILES = 96
private val codec = Json { ignoreUnknownKeys = true }

// A mask must not follow a replaced target, a moved anchor, or a different completion check.
private fun Store.iconKey(script: Script, step: Step): String {
    val folder = iconDirectory(script).parentFile!!
    val identity = Step("", step.kind, step.x, step.y, text = step.text, image = step.image,
        before = step.before, outcome = step.outcome, region = step.region, threshold = step.threshold,
        enhance = step.enhance, templateBox = step.templateBox, verifyResult = step.verifyResult, imageGroup = step.imageGroup)
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(codec.encodeToString(identity).toByteArray())
    for (path in listOf(step.image, step.before)) {
        if (path.isEmpty() || '/' in path || '\\' in path) continue
        val file = File(folder, path)
        digest.update("|${file.length()}@${file.lastModified()}".toByteArray())
    }
    return digest.digest().take(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal fun Store.iconSamples(script: Script, step: Step): List<File> {
    val dir = iconDirectory(script)
    if (step.image.isEmpty() || !dir.isDirectory) return emptyList()
    val key = iconKey(script, step)
    return (0..1).map { File(dir, "$key-$it.jpg") }.filter { it.isFile && it.length() in 1..MAX_BYTES }
        .sortedByDescending { it.lastModified() }
}

internal fun Store.recalledIcon(script: Script, step: Step): Enhancement? {
    val dir = iconDirectory(script)
    if (step.image.isEmpty() || !dir.isDirectory || step.enhance.autoMaskDisabled) return null
    val file = File(dir, "${iconKey(script, step)}.json")
    if (!file.isFile || file.length() !in 1..32768) return null
    return runCatching { codec.decodeFromString<Enhancement>(file.readText()) }
        .getOrNull()?.takeIf { it.weighted && !it.autoMaskDisabled }
}

/** Only called after a stable postcondition. Rotate two observations, with a separate per-script cap. */
internal fun Store.rememberIcon(script: Script, step: Step, sample: ByteArray, learned: Enhancement?) {
    if (sample.isEmpty() || sample.size > MAX_BYTES || step.image.isBlank() || step.enhance.autoMaskDisabled) return
    val folder = iconDirectory(script)
    val key = iconKey(script, step)
    val target = (0..1).map { "$key-$it.jpg" }.minBy { File(folder, it).lastModified() }
    writeIcon(script, target, sample)
    if (learned != null && learned.weighted && !learned.autoMaskDisabled) {
        writeIcon(script, "$key.json", codec.encodeToString(learned).toByteArray())
    }
    val files = folder.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
    var bytes = 0L
    files.forEachIndexed { index, file ->
        bytes += file.length()
        if (index >= MAX_FILES || bytes > MAX_BYTES) file.delete()
    }
}

internal fun Store.clearIconMemory(script: Script) {
    iconDirectory(script).listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
}

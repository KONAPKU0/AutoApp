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
    return (0..2).map { File(dir, "$key-$it.jpg") }.filter { it.isFile && it.length() in 1..MAX_BYTES }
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

/** Always keep the newest observation for validation. Cover distinct backgrounds in older slots. */
internal fun representativeIcons(samples: List<IntArray>): List<Int> {
    if (samples.isEmpty()) return emptyList()
    val keep = mutableListOf(0)
    fun distance(i:Int,j:Int):Int {
        val a=samples[i]
        val b=samples[j]
        if (a.size != b.size || a.isEmpty()) return 0
        return a.indices.sumOf { kotlin.math.abs(a[it]-b[it]) } / a.size
    }
    while (keep.size < 3) {
        fun nearest(index:Int) = keep.minOf { distance(index,it) }
        val best = samples.indices.maxByOrNull(::nearest) ?: break
        if (nearest(best) < 5) break
        keep += best
    }
    return keep
}

/** Reject near-duplicates before rotating the holdout or rerunning optimization. */
internal fun newBackground(sample: IntArray, existing: List<IntArray>) =
    sample.isNotEmpty() && existing.none { prior ->
        prior.size == sample.size && sample.indices.sumOf { kotlin.math.abs(sample[it]-prior[it]) } < sample.size * 5
    }

private fun signature(bytes: ByteArray, box: Region): IntArray? {
    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return null
    return try {
        if (box.left < 0 || box.top < 0 || box.right > bitmap.width || box.bottom > bitmap.height) return null
        val grid = IntArray(12*12*3)
        for (i in 0 until 144) {
            val rgb = bitmap.getPixel(box.left + (box.right-box.left)*(i%12*2+1)/24,
                box.top + (box.bottom-box.top)*(i/12*2+1)/24)
            for (c in 0..2) grid[i*3+c] = (rgb ushr (8*c)) and 255
        }
        grid
    } finally { bitmap.recycle() }
}

internal fun Store.rememberIcon(
    script: Script, step: Step, sample: ByteArray, learned: Enhancement?, distinctOnly: Boolean = false,
): Boolean {
    if (sample.isEmpty() || sample.size > MAX_BYTES || step.image.isBlank() || step.enhance.autoMaskDisabled) return false
    val folder = iconDirectory(script)
    val key = iconKey(script, step)
    val existing = iconSamples(script,step)
    val keep = runCatching {
        val box = requireNotNull(step.templateBox)
        val signatures = (listOf(sample) + existing.map { it.readBytes() }).map { requireNotNull(signature(it,box)) }
        if (distinctOnly && !newBackground(signatures.first(),signatures.drop(1))) return false
        representativeIcons(signatures).drop(1).map { existing[it-1] }
    }.getOrElse { if (distinctOnly) return false else existing.take(1) }
    val target = (0..2).map { File(folder,"$key-$it.jpg") }.first { it !in keep }
    writeIcon(script, target.name, sample)
    val last = keep.maxOfOrNull { it.lastModified() } ?: 0L
    if (target.lastModified() <= last) target.setLastModified(last+1)
    existing.filter { it != target && it !in keep }.forEach { it.delete() }
    if (learned != null && learned.weighted && !learned.autoMaskDisabled) {
        writeIcon(script, "$key.json", codec.encodeToString(learned).toByteArray())
    }
    // Trial vetoes survive sample eviction. The explicit "clear calibration" action removes both.
    val files = folder.listFiles().orEmpty().filter { it.isFile && it != trialLog(script) }
        .sortedByDescending { it.lastModified() }
    var bytes = 0L
    files.forEachIndexed { index, file ->
        bytes += file.length()
        if (index >= MAX_FILES || bytes > MAX_BYTES) file.delete()
    }
    return true
}

internal fun Store.clearIconMemory(script: Script) {
    iconDirectory(script).listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
}

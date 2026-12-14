package com.konpaku.autoapp.data

internal data class ScreenCheck(val title: String, val passed: Boolean, val detail: String)

/** A blank, missing or undecodable sample interrupts the streak, including during slow startup. */
internal class DisplaySamples {
    private var decoded = 0
    private var usable = 0
    private var consecutive = 0
    val ready get() = consecutive >= 3
    fun observe(sample: List<Int>?) {
        if (sample != null) decoded++
        if (sample != null && imageUsable(sample)) {
            usable++
            consecutive++
        } else consecutive = 0
    }
    fun issue() = when {
        decoded == 0 -> "没有可解码的画面，请检查设备服务"
        usable == 0 -> "持续黑屏或纯色画面，请单独打开预览检查加载或兼容性"
        else -> "采集到 ${usable} 次有效画面，未能连续通过 3 次"
    }
}

/** Only distinct profiles from the user's game library can be selected for a read-only launch. */
internal fun List<Game>.forCheck(packages: Set<String>): List<Game> {
    val chosen = distinctBy { it.pkg }.filter { it.pkg in packages }
    require(chosen.size == packages.size && chosen.size in 1..5) { "请勾选 1 至 5 款现有游戏" }
    return chosen
}

internal fun imageUsable(samples: List<Int>): Boolean {
    if (samples.isEmpty()) return false
    val intensity = samples.map { maxOf((it shr 16) and 255,(it shr 8) and 255,it and 255) }
    return intensity.count { it >= 28 } >= maxOf(3,samples.size/100) &&
        intensity.max() - intensity.min() > 20
}

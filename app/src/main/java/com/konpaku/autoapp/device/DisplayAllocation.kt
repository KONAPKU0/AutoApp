package com.konpaku.autoapp.device

import android.hardware.display.DisplayManager
import android.net.LocalServerSocket
import java.io.IOException

internal const val GAME_DISPLAY = "AUTOAPP_VD"
internal const val DISPLAY_BUSY = -2

internal class DisplayBusyException : IllegalStateException(
    "上一个 AutoApp 虚拟屏尚未释放。请先关闭其他版本的预览，稍后再试。"
)

/**
 * Debug and release builds can bind separate Shizuku services. Serialize the
 * check and creation across processes, including when the old service exited.
 * Only the local socket name is used. Never accept a connection or any input.
 */
internal class DisplayAllocation(private val manager: DisplayManager, private val name: String = GAME_DISPLAY) {
    fun <T : Any> allocate(create: () -> T): T? {
        val guard = try {
            LocalServerSocket("com.konpaku.autoapp.display.$name")
        } catch (_: IOException) {
            return null
        }
        return guard.use {
            if (manager.displays.any { it.isValid && it.name == name }) null else create()
        }
    }
}

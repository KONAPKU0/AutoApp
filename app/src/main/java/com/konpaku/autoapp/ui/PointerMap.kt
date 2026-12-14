package com.konpaku.autoapp.ui

// Derived from MAA-Meow's PreviewPointerSlots, with Android MotionEvent pointer IDs.
internal class PointerMap {
    private val owners = IntArray(16) { -1 }
    fun slot(id:Int, action:Int):Int {
        val used = owners.indexOf(id)
        if (action == 1 && used >= 0) owners[used] = -1
        if (used >= 0 || action != 0) return used
        val free = owners.indexOf(-1)
        if (free >= 0) owners[free] = id
        return free
    }
    fun clear() { owners.fill(-1) }
}
internal fun mapPixel(at: Float, size:Int, target:Int) =
    (at * target / size.coerceAtLeast(1)).toInt().coerceIn(0,target - 1)

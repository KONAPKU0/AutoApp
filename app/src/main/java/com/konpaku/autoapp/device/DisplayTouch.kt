package com.konpaku.autoapp.device

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import com.konpaku.autoapp.device.TouchPointerSequence.Kind
import com.konpaku.autoapp.device.TouchPointerSequence.Pointer

/** MAA-Meow touch planning adapted to a single owned, non-primary display. */
internal class DisplayTouch(context: Context) {
    private val input = checkNotNull(context.getSystemService(InputManager::class.java))
    private val target = InputEvent::class.java.getMethod("setDisplayId", Int::class.java)
    private val dispatch = InputManager::class.java.getMethod(
        "injectInputEvent", InputEvent::class.java, Int::class.java)
    private var active = emptyList<Pointer>()
    private var started = 0L

    fun send(display: Int, action: Int, x: Int, y: Int, contact: Int): Boolean {
        val kind = when (action) {
            MotionEvent.ACTION_DOWN -> Kind.Down
            MotionEvent.ACTION_MOVE -> Kind.Move
            MotionEvent.ACTION_UP -> Kind.Up
            else -> return false
        }
        val step = TouchPointerSequence.plan(kind, active, contact, x.toFloat(), y.toFloat())
        if (!step.ok) {
            cancel(display)
            return false
        }
        if (step.cancelFirst && !cancel(display)) return false
        if (active.isEmpty()) started = SystemClock.uptimeMillis()
        val next = step.pointers
        if (!inject(display, step.actionMasked, step.changingIndex, next)) {
            // A failed dispatch can still advance Android's InputVerifier.
            if (step.actionMasked == MotionEvent.ACTION_DOWN) active = next
            cancel(display)
            return false
        }
        active = if (kind == Kind.Up) next.filterNot { it.contact == contact } else next
        return true
    }

    fun cancel(display: Int): Boolean {
        if (active.isEmpty()) return true
        val previous = active
        active = emptyList()
        return inject(display, MotionEvent.ACTION_CANCEL, 0, previous)
    }

    private fun inject(display: Int, masked: Int, changed: Int, pointers: List<Pointer>): Boolean {
        if (display <= 0) return false
        val pointerAction = masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP
        val up = masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_POINTER_UP
        val down = masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_POINTER_DOWN
        val cancel = masked == MotionEvent.ACTION_CANCEL
        val action = if (pointerAction) masked or (changed shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else masked
        val properties = Array(pointers.size) { i -> MotionEvent.PointerProperties().apply {
            id = pointers[i].contact
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = Array(pointers.size) { i -> MotionEvent.PointerCoords().apply {
            x = pointers[i].x
            y = pointers[i].y
            pressure = if (cancel || up && i == changed) 0f else 1f
            size = 1f
        } }
        val motion = MotionEvent.obtain(
            started, SystemClock.uptimeMillis(), action, pointers.size, properties, coords, 0, 0,
            1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, if (cancel) 0x20 else 0)
        return try {
            target.invoke(motion, display)
            // Confirm DOWN synchronously, async for the subsequent MOVE / UP.
            dispatch.invoke(input, motion, if (down) 2 else 0) == true
        } catch (e: ReflectiveOperationException) {
            Log.w("AutoApp.Device", "Cannot send touch to game display", e)
            false
        } finally {
            motion.recycle()
        }
    }
}

/** Like MAA-Meow's PowerController, only pulse the virtual display, never change device settings. */
internal object DisplayActivity {
    private val power by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "power")
            val api = Class.forName("android.os.IPowerManager")
            val proxy = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            val method = api.getMethod("userActivity", Int::class.java, Long::class.java,
                Int::class.java, Int::class.java)
            method to proxy
        }.getOrNull()
    }

    fun pulse(display: Int, uptime: Long) {
        if (display <= 0 || Build.VERSION.SDK_INT < 31) return
        val (method, proxy) = power ?: return
        runCatching { method.invoke(proxy, display, uptime, 0, 0) }
    }
}

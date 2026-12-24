package com.konpaku.autoapp.device.wake

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.view.Display
import android.view.InputEvent
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.konpaku.autoapp.BuildConfig
import com.konpaku.autoapp.device.GAME_DISPLAY
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/** One ephemeral Shizuku binding per scheduled launch. No exported components or game input API. */
class ScheduledWakeDevice(private val context: Context) : IScheduledWake.Stub() {
    private val used = AtomicBoolean()
    override fun destroy() = exitProcess(0)

    @Suppress("DEPRECATION")
    override fun wake(permit: IScheduledPermit): Int {
        val caller = Binder.getCallingUid()
        val token = Binder.clearCallingIdentity()
        return try {
            val shell = context.createPackageContext("com.android.shell",0)
            if (caller != shell.packageManager.getApplicationInfo(BuildConfig.APPLICATION_ID,0).uid ||
                caller !in 10000 until 100000 || !used.compareAndSet(false,true)) {
                return WakeResult.CANCELLED.ordinal
            }
            val end = SystemClock.elapsedRealtime() + 20_000L
            val run = WakeSequence(SystemPanel(shell),{
                SystemClock.elapsedRealtime() < end && permit.active()
            },SystemClock::elapsedRealtime,Thread::sleep)
            run.run { permit.claim() }.ordinal
        } catch (_: Throwable) {
            // Exceptions from input services can contain event descriptions. Never log them.
            WakeResult.UNSUPPORTED.ordinal
        } finally { Binder.restoreCallingIdentity(token) }
    }
}

/** MAA-Meow's wake/dismiss sequence. Require a system-owned recipient, even during
 * focus changes. Never fall back to untargeted input or a command-line credential. */
private class SystemPanel(private val shell:Context) : LockPanel {
    private val display = shell.getSystemService(DisplayManager::class.java)!!
    private val lock = shell.getSystemService(KeyguardManager::class.java)!!
    private val window by lazy { service("window","android.view.IWindowManager") }
    private val input by lazy { service("input","android.hardware.input.IInputManager") }
    private var listener = KeyguardDismissWatcher {}
    private val target = InputEvent::class.java.getMethod("setDisplayId",Int::class.java)
    private val inject by lazy {
        input.first.getMethod("injectInputEventToTarget",InputEvent::class.java,Int::class.java,Int::class.java)
    }
    @Suppress("DEPRECATION")
    private val systemUi by lazy {
        shell.packageManager.getApplicationInfo("com.android.systemui",0).also {
            check(it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.uid in 10000 until 100000)
        }.uid
    }

    private fun service(name:String,iface:String):Pair<Class<*>,Any> {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService",String::class.java)
            .invoke(null,name) as IBinder
        val api = Class.forName(iface)
        return api to checkNotNull(Class.forName(iface+"\$Stub").getMethod("asInterface",IBinder::class.java)
            .invoke(null,binder))
    }

    override fun available():Boolean {
        val activity = service("activity","android.app.IActivityManager")
        if (activity.first.getMethod("getCurrentUserId").invoke(activity.second) != 0) return false
        return display.displays.none { it.isValid && (it.name == GAME_DISPLAY || it.name == "MAA_VD") }
    }

    override fun displayOn() = display.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
    override fun locked() = lock.isKeyguardLocked
    override fun needsPin() = lock.isDeviceLocked
    override fun wakeDisplay() {
        val (api,proxy) = service("power","android.os.IPowerManager")
        api.getMethod("wakeUp",Long::class.java,Int::class.java,String::class.java,String::class.java)
            .invoke(proxy,SystemClock.uptimeMillis(),2,"autoapp:scheduled",shell.packageName)
    }

    override fun dismiss():Boolean {
        listener = KeyguardDismissWatcher {}
        val callback = listener.proxy ?: return false
        val (api,proxy) = window
        api.getMethod("dismissKeyguard",Class.forName("com.android.internal.policy.IKeyguardDismissCallback"),
            CharSequence::class.java).invoke(proxy,callback,null)
        return true
    }
    override fun failedDismiss() = listener.consumeRetryable()

    private fun press(code:Int):Boolean {
        val recipient = systemUi
        val method = inject
        if (!displayOn() || !locked() || !needsPin() || !lock.isDeviceSecure ||
            listener.lastEvent != null || !available()) return false
        val start = SystemClock.uptimeMillis()
        fun deliver(action:Int):Boolean {
            val event = KeyEvent(start,SystemClock.uptimeMillis(),action,code,0,0,
                KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD)
            target.invoke(event,Display.DEFAULT_DISPLAY)
            return method.invoke(input.second,event,2,recipient) == true
        }
        return deliver(KeyEvent.ACTION_DOWN) && deliver(KeyEvent.ACTION_UP)
    }

    override fun pressDigit(value:Int) = value in 0..9 && press(KeyEvent.KEYCODE_0 + value)
    override fun enter() = press(KeyEvent.KEYCODE_ENTER)
}

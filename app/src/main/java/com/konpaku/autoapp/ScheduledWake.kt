package com.konpaku.autoapp

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.view.Display
import com.konpaku.autoapp.device.wake.IScheduledPermit
import com.konpaku.autoapp.device.wake.IScheduledWake
import com.konpaku.autoapp.device.wake.ScheduledWakeDevice
import com.konpaku.autoapp.device.wake.WakeResult
import kotlinx.coroutines.*
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Called by a claimed AUTO alarm or an explicitly confirmed local test. */
internal suspend fun AutoApp.unlockForSchedule(test:Boolean = false, valid: () -> Boolean) {
    val vault = scheduledPin
    if (vault.state.value == PinState.OFF) {
        check(!test) { "未配置定时解锁" }
        return
    }
    val lock = getSystemService(KeyguardManager::class.java)!!
    val displays = getSystemService(DisplayManager::class.java)!!
    fun ready() = displays.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON &&
        !lock.isKeyguardLocked && !lock.isDeviceLocked
    if (ready()) {
        check(!test) { "手机已解锁，未测试 PIN" }
        return
    }
    check(vault.state.value == PinState.ENABLED) { "自动解锁已暂停，请手动解锁并重新配置 PIN" }

    val args = Shizuku.UserServiceArgs(ComponentName(this,ScheduledWakeDevice::class.java))
        .daemon(false).processNameSuffix("autoapp_wake").debuggable(false).version(BuildConfig.VERSION_CODE)
    val remote = CompletableDeferred<IScheduledWake>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name:ComponentName?, binder:IBinder?) {
            if (binder != null && binder.pingBinder()) remote.complete(IScheduledWake.Stub.asInterface(binder))
            else remote.completeExceptionally(IllegalStateException())
        }
        override fun onServiceDisconnected(name:ComponentName?) {
            remote.completeExceptionally(IllegalStateException())
        }
    }
    val live = AtomicBoolean(true)
    val taken = AtomicBoolean(false)
    val expires = SystemClock.elapsedRealtime() + 35_000L
    val armed = AtomicReference<CharArray?>()
    val permit = object : IScheduledPermit.Stub() {
        override fun needsPin() = live.get() && lock.isDeviceSecure && lock.isDeviceLocked
        override fun active():Boolean {
            val uid = Binder.getCallingUid()
            if (uid != 2000 && uid != 0 || !live.get() || SystemClock.elapsedRealtime() >= expires) return false
            return runBlocking(Dispatchers.Main.immediate) {
                val expected = if (armed.get() == null) PinState.ENABLED else PinState.BLOCKED
                live.get() && valid() && vault.state.value == expected
            }
        }

        @Synchronized override fun claim():CharArray? {
            if (!active() || !taken.compareAndSet(false,true) ||
                !lock.isKeyguardLocked || !lock.isDeviceLocked || !lock.isDeviceSecure) return null
            val value = runBlocking { vault.arm() } ?: return null
            armed.set(value)
            var sent = false
            try {
                sent = active()
                return if (sent) value else null
            } finally {
                if (!sent) value.fill('\u0000')
            }
        }
    }
    val result = try {
        Shizuku.bindUserService(args,connection)
        val service = withTimeoutOrNull(12000) { remote.await() } ?: error("连接超时")
        if (!valid()) WakeResult.CANCELLED else withContext(Dispatchers.IO) {
            WakeResult.entries.getOrNull(service.wake(permit)) ?: WakeResult.UNSUPPORTED
        }
    } catch (e:CancellationException) { throw e }
    catch (_:Exception) { WakeResult.UNSUPPORTED }
    finally {
        live.set(false)
        armed.get()?.fill('\u0000')
        runCatching { Shizuku.unbindUserService(args,connection,true) }
    }
    if (test) android.util.Log.i("AutoApp.WakeTest","result=" + result.name)
    check(valid()) { "定时托管已取消或过期" }
    if (result == WakeResult.READY) {
        // Allow the system to finish the screen transition before starting the game.
        delay(500)
        if (valid() && ready()) {
            armed.get()?.let { vault.confirm(it) }
            check(!test || armed.get()!=null) { "系统自行解锁，未使用 PIN" }
            return
        }
    }
    error(when {
        vault.state.value == PinState.BLOCKED -> "未确认解锁，已暂停自动解锁。请手动核对后重新配置 PIN"
        result == WakeResult.BUSY -> "其他虚拟屏正在运行或当前用户不适用，已跳过解锁"
        result == WakeResult.SCREEN_OFF -> "未能唤醒屏幕，请检查设备"
        result == WakeResult.CANCELLED -> "定时解锁已取消"
        else -> "未能确认系统锁屏状态，请手动解锁并检查 Shizuku"
    })
}

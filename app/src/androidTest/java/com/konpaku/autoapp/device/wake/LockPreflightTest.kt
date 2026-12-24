package com.konpaku.autoapp.device.wake

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.BuildConfig
import com.konpaku.autoapp.DeviceLink
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import rikka.shizuku.Shizuku

/** Explicit hardware-only preflight. Never open the vault and never send a credential. */
class LockPreflightTest {
    @Test fun lockedDeviceCanReachTheSystemPrompt() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("lockPreflight") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
        val lock = app.getSystemService(KeyguardManager::class.java)!!
        check(lock.isDeviceLocked && lock.isKeyguardLocked && !app.active)
        val remote = CompletableDeferred<IScheduledWake>()
        val connection = object:ServiceConnection {
            override fun onServiceConnected(name:ComponentName?,service:IBinder?) {
                remote.complete(IScheduledWake.Stub.asInterface(service))
            }
            override fun onServiceDisconnected(name:ComponentName?) {}
        }
        val permission = object: IScheduledPermit.Stub() {
            override fun active() = true
            override fun needsPin() = lock.isDeviceSecure && lock.isDeviceLocked
            override fun claim():CharArray? = null
        }
        val args = Shizuku.UserServiceArgs(ComponentName(app,ScheduledWakeDevice::class.java))
            .daemon(false).processNameSuffix("autoapp_wake").debuggable(false).version(BuildConfig.VERSION_CODE)
        runBlocking {
            withTimeout(12000) {
                while (app.link.access != DeviceLink.Access.READY) {
                    delay(100)
                    withContext(Dispatchers.Main) { app.link.refresh() }
                }
            }
            try {
                Shizuku.bindUserService(args,connection)
                val code = withTimeout(12000) { remote.await() }.wake(permission)
                val result = WakeResult.entries[code]
                check(result == WakeResult.NOT_CONFIGURED) { result.name }
                check(lock.isDeviceLocked)
            } finally { Shizuku.unbindUserService(args,connection,true) }
        }
    }
}

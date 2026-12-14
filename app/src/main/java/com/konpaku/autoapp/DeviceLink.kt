package com.konpaku.autoapp

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konpaku.autoapp.device.GameDevice
import com.konpaku.autoapp.device.IGameDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class DeviceLink(context: Context, private val lost: () -> Unit) {
    enum class Access(val label: String) {
        NO_SERVICE("Shizuku 未运行"), DENIED("授权 Shizuku"), READY("Shizuku 已连接")
    }
    var access by mutableStateOf(Access.NO_SERVICE)
        private set
    @Volatile var device: IGameDevice? = null
        private set
    private var pending: CompletableDeferred<IGameDevice>? = null
    private val args = Shizuku.UserServiceArgs(ComponentName(context, GameDevice::class.java))
        .daemon(false).processNameSuffix("autoapp_display").debuggable(false).version(BuildConfig.VERSION_CODE)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return
            val api = IGameDevice.Stub.asInterface(binder)
            device = api
            pending?.complete(api)
        }
        override fun onServiceDisconnected(name: ComponentName?) = disconnected()
    }
    private fun disconnected() {
        val hadSession = device != null
        device = null
        pending?.completeExceptionally(IllegalStateException("设备服务断开，请重新连接"))
        pending = null
        refresh()
        if (hadSession) lost()
    }
    fun refresh() {
        access = runCatching {
            when {
                !Shizuku.pingBinder() -> Access.NO_SERVICE
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> Access.READY
                else -> Access.DENIED
            }
        }.getOrDefault(Access.NO_SERVICE)
    }
    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { disconnected() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
    }

    fun request() {
        refresh()
        if (access == Access.DENIED) runCatching { Shizuku.requestPermission(126) }.onFailure { refresh() }
    }

    suspend fun connect(): IGameDevice = withContext(Dispatchers.Main.immediate) {
        refresh()
        check(access == Access.READY) { "请先启动并授权 Shizuku" }
        device?.takeIf { it.asBinder().pingBinder() }?.let { return@withContext it }
        val wait = pending ?: CompletableDeferred<IGameDevice>().also {
            pending = it
            try { Shizuku.bindUserService(args, connection) }
            catch (e: Exception) { pending = null; throw e }
        }
        try {
            withTimeoutOrNull(18000) { wait.await() } ?: error("连接虚拟屏服务超时，请检查 Shizuku 权限")
        } finally { if (pending === wait) pending = null }
    }
}

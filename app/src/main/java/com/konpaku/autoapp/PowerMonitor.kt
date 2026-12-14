package com.konpaku.autoapp

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal fun Context.readPower(): PowerReading {
    val info = runCatching { registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
    val level = info?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
    val max = info?.getIntExtra(BatteryManager.EXTRA_SCALE,0) ?: 0
    val hot = runCatching {
        getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }.getOrDefault(false)
    return PowerReading(
        percent = if (max > 0 && level in 0..max) (level * 100L / max).toInt() else null,
        temperature = info?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE)?.takeIf { it in -500..1200 },
        plugged = (info?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0) != 0,
        systemHot = hot
    )
}

/** A single callback per foreground-service instance, independent of frame rate. */
internal class PowerMonitor(private val host: AutoApp, private val changed: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val history = PowerHistory()
    private var alert = PowerAlert(false,false,false)
    var reading by mutableStateOf<PowerReading?>(null)
        private set
    var message by mutableStateOf("")
        private set
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this,60_000L)
        }
    }
    fun start() { handler.post(tick) }
    fun stop() { handler.removeCallbacks(tick) }
    fun refresh() {
        val prefs = host.displayPrefs
        val current = host.readPower()
        reading = current
        val warnings = history.update(SystemClock.elapsedRealtime(),current,
            prefs.getInt(LOW_BATTERY,15),prefs.getInt(HIGH_TEMPERATURE,42))
        val next = if (prefs.getBoolean(POWER_ALERTS,true)) warnings else PowerAlert(false,false,false)
        if (next != alert) {
            alert = next
            message = next.message
            if (message.isNotEmpty()) host.notice = message + " · " + current.summary()
            changed()
        }
    }
}

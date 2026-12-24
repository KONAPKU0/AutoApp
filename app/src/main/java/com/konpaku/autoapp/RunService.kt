package com.konpaku.autoapp

import android.app.*
import android.content.Intent
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.konpaku.autoapp.engine.BackgroundWatch
import com.konpaku.autoapp.engine.Player
import androidx.core.app.NotificationCompat

class RunService : Service() {
    private val host get() = application as AutoApp
    internal val power by lazy { PowerMonitor(host,::update) }
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var wake: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var watched: Player? = null
    private var watch = BackgroundWatch()
    private val tick = Runnable { trackBackground(periodic = true) }

    internal fun trackBackground(periodic:Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { if (host.service === this) trackBackground() }
            return
        }
        val current = host.player?.takeIf { !host.uiResumed && !host.paused && host.inProgress != null }
        if (!periodic && current === watched) return
        main.removeCallbacks(tick)
        fun snapshot(p:Player) = watch.sample(SystemClock.elapsedRealtime(),SystemClock.uptimeMillis(),
            p.framesRead,p.revisions)
        if (current !== watched) {
            watched?.let { host.backgroundReport = "上次 · " + snapshot(it) }
            watch = BackgroundWatch()
            watched = current
        }
        if (current != null) {
            host.backgroundReport = snapshot(current)
            main.postDelayed(tick,3000L)
        }
    }
    override fun onBind(intent:Intent?) = null
    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel("session","游戏运行",NotificationManager.IMPORTANCE_LOW))
        host.service = this
        startForeground(40,notification())
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoApp:play")
        update()
        power.start()
    }

    private fun button(id:Int, cmd:String) = PendingIntent.getService(this,id,
        Intent(this,RunService::class.java).setAction(cmd),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun notification(): Notification {
        val text = listOf(power.message,host.status.ifBlank { "正在准备虚拟屏" })
            .filter { it.isNotBlank() }.joinToString(" · ")
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
            .putExtra("preview",true),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this,"session")
            .setSmallIcon(R.drawable.notif).setContentTitle(listOfNotNull(host.game?.name,host.runningFlow?.name)
                .joinToString(" · ").ifBlank { "AutoApp" })
            .setContentText(text).setContentIntent(open)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if(host.active) addAction(0,if(host.paused) "继续" else "暂停",button(1,"pause"))
                addAction(0,if(host.active || host.preparingAlarm) "停止" else "关闭预览",button(2,"stop"))
            }.build()
    }
    fun update() {
        trackBackground()
        wake?.let {
            if((host.active || host.preparingAlarm) && !host.paused) {
                if(!it.isHeld) it.acquire(4 * 60 * 60 * 1000L)
            } else if(it.isHeld) it.release()
        }
        manager.notify(40,notification())
    }
    override fun onStartCommand(intent:Intent?, flags:Int,startId:Int):Int {
        when(intent?.action) {
            RUN_SCHEDULE -> host.startScheduled(intent.getStringExtra("ticket"), this, startId)
            "pause" -> host.togglePause()
            "stop" -> if(host.active || host.preparingAlarm) host.stopAction() else host.closeGame()
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        watched = null
        power.stop()
        host.service = null
        wake?.let { if(it.isHeld) it.release() }
        super.onDestroy()
    }
}

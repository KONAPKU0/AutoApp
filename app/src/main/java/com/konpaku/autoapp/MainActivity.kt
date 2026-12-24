package com.konpaku.autoapp

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.konpaku.autoapp.ui.AutoTheme
import com.konpaku.autoapp.ui.AppUi

class MainActivity : ComponentActivity() {
    private val host get() = application as AutoApp
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        route(intent)
        setContent { AutoTheme { AppUi(host) {
            if(Build.VERSION.SDK_INT >= 33) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        host.idle.dismiss()
        route(intent)
    }
    private fun route(intent: Intent) {
        if (intent.getBooleanExtra("preview",false) && host.game != null) host.screen = "预览"
        if (intent.getBooleanExtra("openBatch",false) && host.draftFlow == null && host.recorder == null &&
            host.screen != "编辑" && host.busy.isBlank()) {
            host.screen = if (host.game != null && host.paused) "预览" else "托管"
        }
    }
    override fun onResume() {
        super.onResume()
        host.uiResumed = true
        host.service?.trackBackground()
        host.idle.foreground(true)
        host.link.refresh()
        host.scheduler.restore()
    }
    override fun onPause() {
        host.uiResumed = false
        host.service?.trackBackground()
        host.idle.foreground(false)
        super.onPause()
    }
}

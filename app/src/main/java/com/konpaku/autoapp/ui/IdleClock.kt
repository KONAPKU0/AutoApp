package com.konpaku.autoapp.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
internal fun IdleClock(
    gameName: String,
    status: String,
    showInfo: Boolean,
    hint: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // No clock, battery receiver or timer in pure-black mode.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (!showInfo) return@BoxWithConstraints
            val minute by produceState(System.currentTimeMillis() / 60_000L) {
                while (true) {
                    val now = System.currentTimeMillis()
                    value = now / 60_000L
                    delay(60_000L - now % 60_000L)
                }
            }
            val time = remember(minute) {
                clockFormat.format(Instant.ofEpochSecond(minute * 60L).atZone(ZoneId.systemDefault()))
            }
            // Bias within the free space so even long labels stay inside the cutout-safe area.
            val position = BiasAlignment(
                horizontalBias = ((minute * 5) % 13 - 6) / 8f,
                verticalBias = ((minute * 7) % 11 - 5) / 7f,
            )
            val compact = maxHeight < 270.dp
            val size = with(LocalDensity.current) {
                minOf(60.sp.toDp(), maxWidth / 3.6f, maxHeight / 4f).toSp()
            }
            Column(Modifier.align(position).widthIn(max = 360.dp).fillMaxWidth(.9f),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(time, color = Color(0xff94ae9f), fontSize = size, lineHeight = size * 1.12f,
                    fontWeight = FontWeight.Light, maxLines = 1)
                BatteryLabel()
                Spacer(Modifier.height(if (compact) 6.dp else 16.dp))
                Text(gameName.ifBlank { "AutoApp" }, color = Color(0xff8c9991),
                    fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, color = Color(0xff748179), textAlign = TextAlign.Center,
                    fontSize = 13.sp, lineHeight = 19.sp, maxLines = if (compact) 1 else 2,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        if (hint) {
            Text("双击屏幕或按返回键退出挂机", Modifier.padding(vertical = 12.dp),
                color = Color(0xffbee1cd), textAlign = TextAlign.Center, fontSize = 15.sp)
        }
    }
}

@Composable
private fun BatteryLabel() {
    val context = LocalContext.current
    var label by remember { mutableStateOf("") }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
                val mode = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                    BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
                    BatteryManager.BATTERY_STATUS_FULL -> "已充满"
                    else -> "电量"
                }
                label = if (scale > 0 && level in 0..scale) "$mode  ${level * 100 / scale}%" else ""
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    Text(label, color = Color(0xff779782), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
}

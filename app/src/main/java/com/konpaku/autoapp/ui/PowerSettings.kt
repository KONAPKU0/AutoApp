package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.*
import com.konpaku.autoapp.engine.DEFAULT_WAIT_SECONDS
import com.konpaku.autoapp.engine.WAIT_SECONDS
import com.konpaku.autoapp.engine.waitLimits

@Composable
internal fun PowerSettings(host: AutoApp) {
    val prefs = host.displayPrefs
    val monitor = host.service?.power
    val sample by produceState(remember { host.readPower() }, monitor) {
        while (monitor == null) {
            value = host.readPower()
            kotlinx.coroutines.delay(60_000L)
        }
    }
    val reading = monitor?.reading ?: sample
    val warning = monitor?.message.orEmpty()
    val detail = reading.summary()
    if (detail.isNotBlank()) Text(detail,style=MaterialTheme.typography.bodyMedium)
    if (warning.isNotBlank()) Text(warning,color=MaterialTheme.colorScheme.error)
    var adaptive by remember { mutableStateOf(prefs.getBoolean(ADAPTIVE_POLL,true)) }
    var alerts by remember { mutableStateOf(prefs.getBoolean(POWER_ALERTS,true)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("按历史用时和加载状态调整识别频率",Modifier.weight(1f))
        Switch(adaptive,{
            adaptive=it
            prefs.edit().putBoolean(ADAPTIVE_POLL,it).apply()
        })
    }
    Text("加载期间或多次未找到目标时延长检查间隔。仍会核对弹窗和操作结果。",style=MaterialTheme.typography.bodySmall)
    PowerThreshold(host,WAIT_SECONDS,DEFAULT_WAIT_SECONDS,"自适应等待 · 每步最多追加",waitLimits," 秒")
    Text("近期同版本连续成功至少 3 次且接近超时，或临近超时时仍持续加载，可延长等文字、等图片和点击结果的时间。最多追加原时限的一倍，原时限不足 3 秒时不追加。跳过和条件判断保持原时限，追加期间不会重试点击。",
        style=MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("电量和温度提醒",Modifier.weight(1f))
        Switch(alerts,{
            alerts=it
            prefs.edit().putBoolean(POWER_ALERTS,it).apply()
            monitor?.refresh()
        })
    }
    if (alerts) {
        PowerThreshold(host,LOW_BATTERY,15,"低电量",lowLevels,"%")
        PowerThreshold(host,HIGH_TEMPERATURE,42,"电池温度",heatLevels,"℃")
        Text("运行中约每分钟检查一次。系统提示严重发热，或未接电源时约 10 分钟掉电 5 个百分点，也会在应用和运行通知中提醒。仅作提示，不会自动停机。",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PowerThreshold(host:AutoApp,key:String,initial:Int,title:String,values:List<Int>,suffix:String) {
    val prefs = host.displayPrefs
    var selected by remember(key) { mutableIntStateOf(prefs.getInt(key,initial)) }
    Column {
        Text(title,style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            values.forEach { value ->
                FilterChip(selected == value,onClick={
                    selected=value
                    prefs.edit().putInt(key,value).apply()
                    host.service?.power?.refresh()
                },label={ Text(if (key == WAIT_SECONDS && value == 0) "关闭" else "$value$suffix") })
            }
        }
    }
}

package com.konpaku.autoapp.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.PinState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ScheduledPinSection(host: AutoApp, ready: Boolean, automatic: Boolean) {
    val store = host.scheduledPin
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall
    fun submit(pin: String?) {
        if (saving) return
        saving = true
        error = ""
        scope.launch {
            try {
                if (pin == null) store.clear() else store.enable(pin)
                editing = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = if (pin == null) "删除失败，请重试并确认已关闭。" else "未能保存，请重新设置。"
                editing = false
            } finally {
                saving = false
            }
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        val status = when (state) {
            PinState.OFF -> "已关闭"
            PinState.ENABLED -> if (automatic) "已启用" else "未启用自动托管"
            PinState.BLOCKED -> "已暂停"
        }
        Text("定时解锁 · $status",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
        TextButton(enabled=ready && !saving,onClick={ error=""; editing=true }) {
            Text(if (state==PinState.OFF) "设置 PIN" else "重新配置")
        }
        if (state!=PinState.OFF) TextButton(enabled=!saving,onClick={ submit(null) }) {
            Text("关闭并删除",color=colors.error)
        }
    }
    when (state) {
        PinState.OFF -> Text("可选，仅用于定时自动托管和手动确认的解锁测试。",style=style)
        PinState.BLOCKED -> Text("解锁未成功，已暂停自动解锁。请先手动核对锁屏 PIN，再重新配置。",style=style,color=colors.error)
        PinState.ENABLED -> {
            Text("PIN 已保存在本机。关闭定时任务不会删除 PIN。",style=style)
            val idle = ready && !saving && !editing && !host.active && host.busy.isBlank()
            var confirming by remember(idle) { mutableStateOf(false) }
            OutlinedButton(enabled=idle,onClick={ confirming=true }) { Text("测试解锁") }
            if (confirming && idle) AlertDialog(
                onDismissRequest={ confirming=false },
                properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
                title={ Text("测试一次锁屏解锁？") },
                text={
                    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text("本次只测试一次解锁，不会启动游戏或修改定时计划。")
                        Text("确认后请立即按电源键锁屏。AutoApp 不会自动锁屏，约 20 秒后会尝试解锁。")
                        Text("请留在手机旁，不要截屏，锁屏后请勿操作，直到测试结束。")
                        Text("测试失败请手动解锁，可能需要重新配置 PIN。",color=colors.error)
                    }
                },
                confirmButton={
                    Button(onClick={
                        if (confirming && !host.active && host.busy.isBlank() && store.state.value==PinState.ENABLED) {
                            confirming=false
                            host.testScheduledUnlock()
                        }
                    }) { Text("确认测试") }
                },
                dismissButton={ TextButton(onClick={ confirming=false }) { Text("取消") } }
            )
        }
    }
    if (error.isNotEmpty()) Text(error,color=colors.error,style=style)
    if (editing) PinDialog(saving,close={ editing=false },enable={ submit(it) })
}

/** Never bind credentials to an editable field, autofill service, clipboard or saved instance state. */
@Composable
private fun PinDialog(saving: Boolean, close: () -> Unit, enable: (String) -> Unit) {
    val owner = LocalContext.current as ComponentActivity
    val original = remember { CharArray(16) }
    val input = remember { CharArray(16) }
    var originalSize by remember { mutableIntStateOf(0) }
    var size by remember { mutableIntStateOf(0) }
    var mismatch by remember { mutableStateOf(false) }
    val confirm = originalSize != 0
    fun reset() {
        original.fill('\u0000')
        input.fill('\u0000')
        originalSize = 0
        size = 0
        mismatch = false
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                reset()
                close()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            original.fill('\u0000')
            input.fill('\u0000')
        }
    }
    AlertDialog(onDismissRequest={ if (!saving) close() },
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={ Text(if (confirm) "再次输入锁屏 PIN" else "设置锁屏 PIN") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                val style = MaterialTheme.typography.bodySmall
                Text("仅用于定时自动托管和手动确认的解锁测试。PIN 在本机加密保存，执行时交给 Shizuku 解锁服务。请只在你信任的设备上启用。",style=style)
                Text("手机解锁后旁人可能操作，任务结束后按系统设置锁屏。提交 PIN 后未能确认解锁，将暂停自动解锁，直到重新配置。",
                    style=style,color=MaterialTheme.colorScheme.error)
                Text(if (size==0) "请输入 4 至 16 位数字" else "●".repeat(size),
                    Modifier.align(Alignment.CenterHorizontally),style=MaterialTheme.typography.titleMedium)
                if (mismatch) Text("两次输入不同，请再次确认。",style=style,color=MaterialTheme.colorScheme.error)
                for (line in listOf("123","456","789","*0<")) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        for (key in line) {
                            val digit = key in '0'..'9'
                            val available = when (key) {
                                '*' -> confirm || size>0
                                '<' -> size>0
                                else -> digit && size<input.size
                            }
                            FilledTonalButton(enabled=!saving && available,modifier=Modifier.weight(1f),
                                contentPadding=PaddingValues(horizontal=4.dp,vertical=10.dp),
                                onClick={
                                    mismatch = false
                                    when {
                                        key=='*' -> reset()
                                        key=='<' && size>0 -> input[--size]='\u0000'
                                        digit && size<input.size -> input[size++]=key
                                    }
                                }) { Text(when (key) { '*' -> "重填"; '<' -> "退格"; else -> key.toString() }) }
                        }
                    }
                }
            }
        },
        confirmButton={
            Button(enabled=!saving && size in 4..16,onClick={
                if (!confirm) {
                    originalSize = size
                    input.copyInto(original)
                } else if (size==originalSize && original.contentEquals(input)) {
                    val pin = String(input,0,size)
                    reset()
                    enable(pin)
                } else mismatch = true
                input.fill('\u0000')
                size = 0
            }) { Text(if (saving) "保存中" else if (confirm) "启用定时解锁" else "下一步") }
        },
        dismissButton={ TextButton(enabled=!saving,onClick=close) { Text("取消") } })
}

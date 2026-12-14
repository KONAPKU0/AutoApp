package com.konpaku.autoapp.ui

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.BuildConfig
import com.konpaku.autoapp.IDLE_AUTO
import com.konpaku.autoapp.IDLE_BLACK
import com.konpaku.autoapp.ai.CheckState
import kotlinx.coroutines.*

@Composable
internal fun Settings(host:AutoApp,ask:()->Unit,portrait:Boolean,onPortrait:(Boolean)->Unit) {
    var key by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(host.assistant.enabled) }
    var saving by remember { mutableStateOf(false) }
    val checkState by host.assistant.checkStatus.collectAsState()
    val testing = checkState == CheckState.Running
    val scope = rememberCoroutineScope()
    val window = (LocalContext.current as Activity).window
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
    }
    fun configure(value:String) {
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { host.assistant.configure(value) }
                enabled = host.assistant.enabled
                key = ""
                host.notice = if(enabled) "已保存，录制后自动分析" else "已移除密钥"
            } catch(e:Exception) {host.notice="密钥保存失败，请检查输入"}
            finally { saving=false }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(18.dp)) {
        Group("设备与通知") {
            AccessPill(host)
            Text("后台任务可在通知栏暂停、继续或停止。",fontSize=14.sp)
            OutlinedButton(onClick=ask) {Text("允许任务通知")}
            ReadinessPanel(host)
            HorizontalDivider()
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text("主界面保持竖屏",Modifier.weight(1f))
                Switch(checked=portrait,onCheckedChange=onPortrait)
            }
            Text("关闭后主界面跟随手机方向。预览默认按游戏方向打开，展开浮标可临时切换横竖屏。",fontSize=14.sp)
        }
        Group("息屏挂机") {
            Text("游戏在虚拟屏继续运行，手机保持唤醒。单击查看进度，双击或按返回键退出。",fontSize=14.sp,lineHeight=21.sp)
            IdleOption(host, IDLE_AUTO, "启动托管时自动进入")
            IdleOption(host, IDLE_BLACK, "隐藏时钟，保持纯黑")
            Text("仅在 AutoApp 前台生效。切换应用、任务暂停或结束后恢复亮度。",fontSize=13.sp,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Group("备份与素材") {
            BackupSettings(host)
        }
        Group("性能与电量") { PowerSettings(host) }
        Group("AI 辅助录制") {
            Text(if(enabled) "DeepSeek Flash · 已开启" else "DeepSeek Flash · 未配置",color=MaterialTheme.colorScheme.primary)
            Text("配置后，录制结束时会将经过筛选的局部按钮图和识别文字发给 DeepSeek。不会发送整屏。API 用量由你的账号承担，回放始终在本地完成。",fontSize=14.sp,lineHeight=22.sp)
            OutlinedTextField(key,{key=it},Modifier.fillMaxWidth(),singleLine=true,enabled=!saving && !testing,
                label={ Text(if(enabled)"替换 API Key" else "API Key") }, visualTransformation=PasswordVisualTransformation())
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={configure(key.trim())},enabled=!saving && !testing && key.isNotBlank()) {Text("加密保存并启用")}
                if(enabled) TextButton(onClick={configure("")},enabled=!saving && !testing) { Text("清除密钥") }
            }
            HorizontalDivider()
            Text(when {
                key.isNotBlank() -> "请先保存新密钥，再测试连接。"
                !enabled -> "保存密钥后即可测试连接。"
                else -> "仅发送一次本地生成的示例按钮和「每日任务」文字，不读取游戏画面。测试会消耗少量 API 额度。"
            }, fontSize=13.sp, lineHeight=19.sp, color=MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = { scope.launch(Dispatchers.IO) { host.assistant.testConnection() } },
                enabled = enabled && !saving && !testing && key.isBlank()
            ) {
                if (testing) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth=2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if(testing) "正在测试…" else "测试 DeepSeek")
            }
            val done = checkState as? CheckState.Done
            if (done != null && key.isBlank()) {
                Text(done.display, fontSize=14.sp, lineHeight=20.sp,
                    color=if(done.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        }
        Group("本地识别") {
            Text("PP-OCRv5 · 简体中文、繁體中文、日本語、English",fontSize=14.sp)
            var result by remember { mutableStateOf("") }
            OutlinedButton(onClick={
                result = "检测中…"
                scope.launch {
                    result = withContext(Dispatchers.Default) {
                        runCatching { host.vision.selfTest().entries.joinToString("\n") { (ref,actual) ->
                            ref + if(ref == actual) "   ✓" else "   →   " + actual
                        } }.getOrElse { "本地模型加载失败" }
                    }
                }
            },enabled=result!="检测中…") { Text("检测四语识别") }
            if(result.isNotEmpty()) Text(result)
        }
        Text("AutoApp  " + BuildConfig.VERSION_NAME + "  ·  AGPL-3.0\n基于 MAA-Meow 设备控制组件开发",fontSize=12.sp,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun IdleOption(host: AutoApp, key: String, label: String) {
    val prefs = host.displayPrefs
    var checked by remember(key) { mutableStateOf(prefs.getBoolean(key, false)) }
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked=checked,onCheckedChange={
            checked = it
            prefs.edit().putBoolean(key,it).apply()
        })
    }
}

@Composable private fun Group(title:String,content:@Composable ColumnScope.()->Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(title,fontSize=18.sp,fontWeight=FontWeight.Bold)
            content()
        }
    }
}

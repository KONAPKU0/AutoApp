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
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.data.clearIconMemory
import kotlinx.coroutines.*

@Composable
internal fun Settings(host:AutoApp,ask:()->Unit,portrait:Boolean,onPortrait:(Boolean)->Unit) {
    var key by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(host.assistant.enabled) }
    var options by remember { mutableStateOf(host.assistant.options) }
    fun change(value: AssistOptions) {
        options = value
        host.assistant.updateOptions(value)
    }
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
                options = host.assistant.options
                key = ""
                host.notice = if(enabled) "已保存密钥，录后分析按下方开关执行" else "已移除密钥"
            } catch(e:Exception) {host.notice="密钥保存失败，请检查输入"}
            finally { saving=false }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(18.dp)) {
        Group("首页模式") {
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                FilterChip(host.simpleHome, { host.chooseHome(true) }, { Text("极简模式") })
                FilterChip(!host.simpleHome, { host.chooseHome(false) }, { Text("专业模式") })
            }
            Text("极简模式打开今日进度，编辑器将体检、录制建议和异常处理收在「重新分析、历史与更多」。专业模式打开游戏库并常驻这些工具。切换后保留托管选择。",fontSize=14.sp)
        }
        Group("设备与通知") {
            AccessPill(host)
            Text("后台任务可在通知栏暂停、继续或停止。",fontSize=14.sp)
            Text("后台诊断",style=MaterialTheme.typography.titleSmall)
            Text(host.backgroundReport.ifBlank { "播放时切到桌面或其他应用，返回后可查看最近一段读图和调度记录。仅保留在当前进程。" },
                style=MaterialTheme.typography.bodySmall)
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
            CorrectionSettings(host)
        }
        Group("性能与电量") { PowerSettings(host) }
        Group("图片匹配") {
            var confirmClear by remember { mutableStateOf(false) }
            AssistSwitch("自动蒙版", options.mask) { change(options.copy(mask = it)) }
            var embedding by remember { mutableStateOf(host.vision.useEmbedding) }
            AssistSwitch("本地视觉模型",embedding) {
                embedding = it
                host.displayPrefs.edit().putBoolean("iconEmbedding",it).apply()
            }
            Text("试识别会比较图标的视觉特征。回放仅复核低分或有反例的候选，拒绝近似错误目标。模型离线运行。",
                style = MaterialTheme.typography.bodySmall)
            Text("录制、重新识别和框选模板时，优先保留稳定的图标轮廓，忽略动态背景。关闭后仍使用已保存的模板。", style = MaterialTheme.typography.bodySmall)
            if (options.mask) {
                AssistSwitch("回放时校准图标", options.adaptIcons) { change(options.copy(adaptIcons = it)) }
                Text("确认点击结果后，本机保留每个图标最多三张不同背景的样本。手绘蒙版不会被替换。", style = MaterialTheme.typography.bodySmall)
                if (options.adaptIcons) {
                    IdleOption(host,com.konpaku.autoapp.engine.AUTO_OPTIMIZE_ICONS,"成功后自动优化图标")
                    Text("下次运行生效。普通图片点击积累三张不同背景的成功样本后，自动比较蒙版，核对最新样本和完成页反例。先用原规则，未命中时再复核优化方案。中断或结果未通过会撤回方案，不改脚本。",style=MaterialTheme.typography.bodySmall)
                    IdleOption(host,com.konpaku.autoapp.engine.AUTO_REPAIR,"超时后试用已验证蒙版")
                    Text("普通小图标超时后，核对至少两张成功样本、录制的完成页反例和两帧现场。只点一次，结果通过才在本机记住。下次复核失败即回退，不修改脚本。",style=MaterialTheme.typography.bodySmall)
                }
            }
            MaskTrialSettings(host)
            IdleOption(host,com.konpaku.autoapp.engine.AUTO_OFFSET,"超时后找回偏移的导航按钮")
            Text("下次运行生效，仅用于默认暂停策略。任务、邮件等导航文字或带文字锚点的图标移出原框时，核对录制前后画面、页面地标与两帧现场。每个脚本最多一次，未确认结果就暂停，不修改原脚本。可在运行路径查看偏移量。",style=MaterialTheme.typography.bodySmall)
            TextButton(enabled = !host.active && host.busy.isBlank(), onClick = { confirmClear = true }) {
                Text("清除图标校准记录")
            }
            if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
                title = { Text("清除本机校准记录？") },
                text = { Text("删除回放收集的样本、自动校准参数、修复记录和暂停试用的设置。保留脚本、录制素材和已保存的蒙版。") },
                confirmButton = { TextButton(enabled = !host.active && host.busy.isBlank(), onClick = {
                    confirmClear = false
                    val scripts = host.scripts
                    scope.launch {
                        withContext(Dispatchers.IO) { scripts.forEach { host.store.clearIconMemory(it) } }
                        host.notice = "已清除图标校准记录"
                    }
                }) { Text("清除") } },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
        }
        Group("AI 辅助录制") {
            Text("录制时在本机分析。提醒在松手后出现，点击浮层可调整目标，继续操作会自动收起。",fontSize=14.sp,lineHeight=22.sp)
            AssistSwitch("实时分析与浮窗提醒",options.realtime){ change(options.copy(realtime=it)) }
            if (options.realtime) {
                AssistSwitch("同页采样进度与点击反馈",options.captureHints){ change(options.copy(captureHints=it)) }
                if (options.captureHints) Text("图标背景在动时，稍停片刻再点。录制器会自动采集同页画面，不延迟触控。点击后一段时间没有明显变化，可标记到录后检查。",
                    style = MaterialTheme.typography.bodySmall)
                AssistSwitch("每次点击都提示",options.eachTap){ change(options.copy(eachTap=it)) }
                if (!options.eachTap) Text("仅在发现可改进的步骤时提醒。",style=MaterialTheme.typography.bodySmall)
                AssistSwitch("自动收集未处理的低可信度提示", options.collectMissed) {
                    change(options.copy(collectMissed = it))
                }
                if (options.collectMissed) Text("文字识别不清、页面仍在加载或点击后未见明显变化时，未处理的提醒会自动加入「集中检查」。点「忽略」可跳过。",
                    style = MaterialTheme.typography.bodySmall)
                AssistSwitch("识别不清时尝试增强",options.enhance){ change(options.copy(enhance=it)) }
            }
            AssistSwitch("录完自动打开集中检查",options.review){ change(options.copy(review=it)) }
            HorizontalDivider()
            Text(if(enabled) "DeepSeek Flash · 已保存密钥" else "DeepSeek Flash · 未配置",color=MaterialTheme.colorScheme.primary)
            Text("录后分析可生成中文步骤名、推荐目标和结果，保留手动修改。云端调用可能产生费用，回放始终在本机完成。",fontSize=14.sp,lineHeight=22.sp)
            Text("AI 提示随步骤保存在本机，导出脚本备份时一并包含。修改识别条件后，原提示将标记为已过期。",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(key,{key=it},Modifier.fillMaxWidth(),singleLine=true,enabled=!saving && !testing,
                label={ Text(if(enabled)"替换 API Key" else "API Key") }, visualTransformation=PasswordVisualTransformation())
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={configure(key.trim())},enabled=!saving && !testing && key.isNotBlank()) {Text("加密保存")}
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
                enabled = enabled && !saving && !testing && key.isBlank() && !host.active &&
                    !host.preparingAlarm && host.runningFlow == null && host.incidentEdit == null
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
            HorizontalDivider()
            AssistSwitch("录制结束后调用 DeepSeek",options.cloud,enabled){ change(options.copy(cloud=it)) }
            if (options.cloud) {
                AssistSwitch("生成中文步骤名",options.titles){ change(options.copy(titles=it)) }
                AssistSwitch("翻译按钮与候选标志",options.translation){ change(options.copy(translation=it)) }
                AssistSwitch("推荐识别方式与等待时间",options.matching){ change(options.copy(matching=it)) }
                AssistSwitch("推荐完成条件",options.results,options.words){ change(options.copy(results=it)) }
                AssistSwitch("整段建议 · 重复和可选分支",options.sequence,options.words && options.matching){
                    change(options.copy(sequence=it))
                }
                AssistSwitch("跳过已有完成标志的常规导航",options.skipSimple){ change(options.copy(skipSimple=it)) }
                Text("整段建议需要 OCR 文字和识别推荐。最多分析 120 个顶层步骤，仅增加一次文字请求，需自行核对后编辑。回放、托管和异常诊断始终离线。", style=MaterialTheme.typography.bodySmall)
                if (!options.allowPost) Text("至少选择一种数据和一种分析功能后才会调用。",color=MaterialTheme.colorScheme.error)
            }
            AssistSwitch("复用本机已验证的建议",options.reuse){ change(options.copy(reuse=it)) }
            RecordingBudget(host,options,::change)
            HorizontalDivider()
            Text("允许发送的数据",fontWeight=FontWeight.SemiBold)
            AssistSwitch("OCR 文字",options.words){ change(options.copy(words=it)) }
            AssistSwitch("点击附近的局部截图",options.crops){ change(options.copy(crops=it)) }
            AssistSwitch("完整游戏画面",options.full){ change(options.copy(full=it)) }
            Text("截图可能含聊天和账号信息，即使关闭文字也可能在图片中看见。检测到登录、验证或支付页面时不分析。关闭 OCR 文字也会停用结果推荐和整段建议。",style=MaterialTheme.typography.bodySmall)
        }
        Group("离线回测") {
            val cache=host.store.replayEvidence
            var saveFrames by remember { mutableStateOf(cache.enabled) }
            var bytes by remember { mutableLongStateOf(0L) }
            var clearing by remember { mutableStateOf(false) }
            LaunchedEffect(host.active,clearing) {
                if (!clearing) bytes=withContext(Dispatchers.IO) { cache.used() }
            }
            AssistSwitch("成功回放留样",saveFrames,!host.active && !clearing) {
                host.displayPrefs.edit().putBoolean(com.konpaku.autoapp.data.REPLAY_EVIDENCE,it).apply()
                cache.enabled=it
                saveFrames=it
            }
            Text("仅在正常回放验证通过后，在本机保留最近的完整游戏画面，用于补查缺图或过期的步骤。总上限 48 MiB，超限淘汰旧图，不写入脚本或备份。关闭后停止采集和读取，已有截图可单独清除。",
                style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!host.active && !clearing && bytes>0L,onClick={
                clearing=true
                scope.launch {
                    try {
                        val ok=withContext(Dispatchers.IO) { cache.clear() }
                        host.notice=if (ok) "已清除实跑留样" else "部分留样未能清除"
                    } finally { clearing=false }
                }
            }) { Text("清除实跑留样 · ${(bytes+1023)/1024} KiB") }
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
@Composable
private fun AssistSwitch(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant)
        Switch(checked = checked, enabled = enabled, onCheckedChange = change)
    }
}

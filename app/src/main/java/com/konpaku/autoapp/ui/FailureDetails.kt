package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.*
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.TaskRecord
import com.konpaku.autoapp.data.TaskState
import com.konpaku.autoapp.engine.TemplateCorrection
import com.konpaku.autoapp.engine.TemplateReport
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FailureDetails(host: AutoApp, record: TaskRecord, script: Script?, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var inspectError by remember { mutableStateOf(false) }
    val evidence by produceState<Inspection?>(null, script, record) {
        value = null
        if (script != null) {
            try {
                value = withContext(Dispatchers.IO) { FailureInspector(host.store, host.vision).inspect(script, record) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                inspectError = true
            }
        }
    }
    val properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)
    Dialog(onDismissRequest = close, properties = properties) {
        Surface(modifier = Modifier.fillMaxWidth(.94f).widthIn(max = 620.dp).fillMaxHeight(.9f),
            shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                Text("异常诊断", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(record.scriptName + if (record.step > 0) " · 第 ${record.step} 步" else "",
                        style = MaterialTheme.typography.titleMedium)
                    if (record.reason.isNotBlank()) Text(record.reason, color = colors.error)
                    if (record.state == TaskState.REVIEW) {
                        Text("请在游戏中核对实际结果，再到托管页处理待核实项。诊断不会改变完成记录。",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    when {
                        script == null -> Text("原脚本已移除，仅保留执行记录。")
                        inspectError -> Text("无法读取现场。请检查脚本素材与本地识别设置。")
                        evidence == null -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("正在本地比对画面…")
                        }
                        else -> evidence?.let { entry ->
                            key(entry) { FailureAnalysis(host, script, record, entry, close) }
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = close) { Text("关闭") }
                    if (script != null) {
                        TextButton(enabled = !host.active && host.busy.isBlank(), onClick = {
                            close()
                            host.openEditor(script)
                        }) { Text("编辑脚本") }
                    }
                }
            }
        }
    }
}

@Composable
private fun FailureAnalysis(
    host: AutoApp, script: Script, record: TaskRecord, inspection: Inspection, close: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val report = inspection.diagnosis
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf(false) }
    var advice by remember { mutableStateOf<Advice?>(null) }
    var error by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var offerRecording by remember { mutableStateOf(false) }
    val ready = !host.active && host.busy.isBlank() && !waiting
    if (inspection.stale) {
        Text("这次执行后脚本已修改。仅查看当时的现场，避免把建议用在其他步骤。", color = colors.error)
    }
    if (inspection.recorded != null || inspection.failure != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            inspection.recorded?.let {
                Picture(it, if (inspection.templateOnly) "目标素材" else "录制画面", Modifier.weight(1f))
            }
            inspection.failure?.let { Picture(it, "异常现场", Modifier.weight(1f)) }
        }
    }
    if (inspection.failure == null) {
        Text(if (report.sensitive) "敏感页面不展示现场，也不会调用 AI。" else "没有可用的本次异常截图。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    } else if (report.step != null) {
        Text(buildList {
            add("操作目标 · ${report.target.explanation}")
            if (report.result != Finding.UNKNOWN) add("结果标志 · ${report.result.explanation}")
            if (report.loading) add("检测到加载提示")
            if (report.changedPage) add("与录制时的菜单文字不一致")
        }.joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
    }
    TemplateRepairPanel(host, script, record, inspection, close)
    SuggestionPanel("本地判断", report.local)
    ResumePanel(host,script,record,inspection,close)
    LearnVariant(host,script,record,inspection,close)
    if (host.player?.templateIncident?.matches(script, record) != true)
        inspection.repair?.let { TargetRepair(host,script,record,report,it,ready,close) }
    val ai = advice
    if (ai != null) {
        if (ai == report.local) Text("DeepSeek 与本地建议一致", color = colors.primary)
        else SuggestionPanel("DeepSeek 建议", ai)
    } else if (report.canSend) {
        if (host.assistant.diagnosticEnabled) {
            Text(if (report.dialog != null) "仅发送弹窗类别、匹配状态和建议选项，不上传弹窗文字或图片。消耗少量 API 额度。"
                else "点击后会向 DeepSeek 发送匹配状态和白名单菜单文字，消耗少量 API 额度。图片、原始日志、脚本和游戏名称仅留在手机。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            OutlinedButton(enabled = !waiting && host.busy.isBlank() && (!host.active || host.paused), onClick = {
                waiting = true
                error = ""
                scope.launch {
                    try {
                        advice = withContext(Dispatchers.IO) { host.assistant.diagnose(report) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "未获得可用的 AI 建议，可继续使用本地判断。"
                    } finally { waiting = false }
                }
            }) { Text(if (waiting) "正在分析…" else "请 DeepSeek 分析") }
        } else Text("当前使用本地判断，可在设置中启用 DeepSeek。", style = MaterialTheme.typography.bodySmall)
    }
    if (error.isNotBlank()) Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall)
    if (report.canReRecord && !inspection.stale) {
        OutlinedButton(enabled = ready, onClick = { offerRecording = true }) {
            Text("局部重录第 ${record.step} 步")
        }
        if (offerRecording) {
            AlertDialog(
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                onDismissRequest = { offerRecording = false },
                title = { Text("重录这一处操作？") },
                text = {
                    Text("将打开游戏预览。请先回到「${report.step?.name}」的起始页面，确认没有重复领取等风险，再开始录制。结束后用新内容替换这一步。")
                },
                confirmButton = {
                    TextButton(enabled = ready, onClick = {
                        offerRecording = false
                        if (host.scripts.singleOrNull { it.id == script.id } == script) {
                            close()
                            host.openEditor(script)
                            host.recordEdit(script, record.step - 1, 1)
                        } else error = "脚本已变更，请重新检查。"
                    }) { Text("进入预览") }
                },
                dismissButton = { TextButton(onClick = { offerRecording = false }) { Text("取消") } }
            )
        }
    }
    val next = report.proposedTimeout()
    if (next != null && (ai == Advice.WAIT || report.local == Advice.WAIT)) {
        val original = requireNotNull(report.step)
        Button(enabled = ready, onClick = { confirm = true }) { Text("预览超时调整") }
        if (confirm) {
            AlertDialog(
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                onDismissRequest = { confirm = false },
                title = { Text("调整第 ${record.step} 步") },
                text = {
                    Text("「${original.name}」识别超时\n${original.timeoutMs} ms → $next ms\n\n只修改这一项。保存后从下次运行生效，不会立即操作游戏。")
                },
                confirmButton = {
                    TextButton(enabled = ready, onClick = {
                        confirm = false
                        val current = host.scripts.singleOrNull { it.id == script.id }
                        val change = runCatching {
                            check(current == script && !inspection.stale)
                            report.applyConfirmedTimeout(script, record.step - 1)
                        }.getOrNull()
                        if (change == null) error = "脚本已变更，请重新检查。"
                        else {
                            close()
                            host.saveEdit(change)
                        }
                    }) { Text("确认保存") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
            )
        }
    }
}

@Composable
private fun TemplateRepairPanel(
    host: AutoApp, script: Script, record: TaskRecord, entry: Inspection, close: () -> Unit,
) {
    val incident = host.player?.templateIncident ?: return
    val info = entry.diagnosis
    if (!host.paused || host.inProgress !== script || !incident.matches(script, record) || entry.stale ||
        entry.failure == null || info.sensitive || info.popup || info.pending || info.disconnected ||
        info.changedPage || info.loading || info.result == Finding.PRESENT || info.result == Finding.MULTIPLE) return
    val scope = rememberCoroutineScope()
    var finished by remember(incident) { mutableStateOf(false) }
    var message by remember(incident) { mutableStateOf("") }
    val report by produceState<TemplateReport?>(null, incident) {
        try {
            value = withContext(Dispatchers.Default) { TemplateCorrection.inspect(incident, host.store, host.vision) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "无法验证目标，请手动核对。" }
        finally { finished = true }
    }
    fun percent(n: Float) = "${(n * 100).roundToInt()}%"
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("图标匹配诊断", style = MaterialTheme.typography.titleMedium)
            val result = report
            if (!finished) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在对比图标与动态背景…")
            } else if (result != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Picture(result.source, "原模板", Modifier.weight(1f))
                    Picture(result.failure, "现场同位置", Modifier.weight(1f))
                }
                Text(result.message)
                val prior = result.previous?.let(::percent) ?: "未唯一匹配"
                Text("原规则 $prior  ·  要求 ${percent(incident.step.threshold)}")
                val fix = result.correction
                if (fix != null) {
                    Text("${fix.method}  ${percent(fix.score)}  ·  要求 ${percent(fix.revised.threshold)}",
                        color = MaterialTheme.colorScheme.primary)
                    Text("将保存新蒙版、关闭本步自动重试，保留原点击偏移。实时复核通过后会实际点击并继续本轮。结束后可在脚本的「历史版本」中撤销。",
                        style = MaterialTheme.typography.bodySmall)
                    Button(enabled = host.busy.isBlank(), onClick = {
                        message = ""
                        scope.launch {
                            try {
                                host.applyTemplateCorrection(fix, record)
                                close()
                            } catch (e: CancellationException) { throw e }
                            catch (e: IllegalStateException) { message = e.message?.take(90) ?: "复核失败，已保留暂停" }
                            catch (_: Exception) { message = "无法应用修复，请检查设备和本地素材。" }
                        }
                    }) { Text(if (host.busy.isBlank()) "应用推荐并继续" else host.busy) }
                }
            } else if (message.isBlank()) Text("未找到安全的修复方案，请先人工核对。")
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SuggestionPanel(source: String, item: Advice) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$source · ${item.title}", fontWeight = FontWeight.SemiBold)
            Text(item.explanation, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Picture(bitmap: Bitmap, label: String, modifier: Modifier) {
    var expand by remember { mutableStateOf(false) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Column(modifier.clickable { expand = true }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Image(image, label, Modifier.fillMaxWidth().height(108.dp).background(Color.Black, RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit)
        Text("$label · 放大", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
    }
    if (expand) Dialog(onDismissRequest = { expand = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).clickable { expand = false }.padding(12.dp)) {
            Image(image, label, Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
            Text("$label · 点击关闭", color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

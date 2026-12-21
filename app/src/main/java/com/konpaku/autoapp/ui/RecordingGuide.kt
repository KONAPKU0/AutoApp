package com.konpaku.autoapp.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp

private val AutoApp.onboarding
    get() = getSharedPreferences("onboarding", Context.MODE_PRIVATE)

internal fun AutoApp.needsRecordingGuide() = !onboarding.getBoolean("recordingGuideSeen", false)

@Composable
internal fun RecordingGuide(host: AutoApp, close: () -> Unit, preview: (() -> Unit)? = null, start: () -> Unit) {
    fun confirm(action: () -> Unit) {
        host.onboarding.edit().putBoolean("recordingGuideSeen", true).apply()
        close()
        action()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("第一次录制") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("一次演示一件事。日常建议从主页开始，做完回到主页。多个脚本可在「流程」中排序。")
                Text("等页面加载完成再操作。轻点右侧浮标，可以开始、暂停、继续和结束录制。")
                Text("对刚才的点击没把握时，用「标记上一步」。录完后会在集中检查里列出。")
                Text("操作前后的画面会保存在手机里。登录、支付和查看私人消息前请暂停录制。",
                    color = MaterialTheme.colorScheme.error)
                Text(if (host.assistant.postEnabled) "已开启 AI 辅助。录制中仅本地分析。录后按设置发送允许的文字或截图给 DeepSeek。"
                    else "当前仅在手机上分析录制内容。",
                    style = MaterialTheme.typography.bodySmall)
                if (preview != null) OutlinedButton(
                    onClick = { confirm(preview) }, modifier = Modifier.fillMaxWidth()
                ) { Text("先进入预览，准备好再录") }
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm(start) }) {
                Text(if (preview != null) "打开并录制" else "开始录制")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun RecordingSaved(count: Int, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("已保存 $count 步", style = MaterialTheme.typography.titleSmall)
                Text("打开「录制建议」预览条件分支、等待和完成标志。勾选并应用后可在历史中撤销。试跑会实际操作游戏，请确认起始画面。",
                    style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = close) { Icon(Icons.Default.Close, "关闭录制提示") }
        }
    }
}

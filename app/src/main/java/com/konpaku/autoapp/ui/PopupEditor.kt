package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.GameAssist
import com.konpaku.autoapp.data.PopupKind
import com.konpaku.autoapp.data.PopupRule
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.popupDigest
import com.konpaku.autoapp.engine.supportsPopup

@Composable
internal fun PopupEditor(
    cfg: GameAssist, index: Int, scripts: List<Script>,
    close: () -> Unit, update: (GameAssist) -> Unit,
) {
    val old = cfg.popups.getOrNull(index)
    if (old != null && old.learnedFrom.isNotEmpty()) {
        val action = scripts.find { it.id==old.scriptId }?.steps?.singleOrNull()
        AlertDialog(onDismissRequest = close, title = { Text("已记住「${old.title}」") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("仅在同游戏同规格下按完整标题、位置及关闭图案响应。每份脚本最多一次。")
                    if (action != null) {
                        Text("关闭图案位置 · ${action.x}, ${action.y}")
                        Text("返回标志 · " + action.outcome?.text.orEmpty().ifBlank { "图片模板" })
                    }
                    Text("可用列表开关停用。移除规则后，响应脚本仍保留，可单独删除。返回上一页后点「保存」生效。")
                }
            },
            confirmButton = { TextButton({ update(cfg.copy(popups = cfg.popups - old)) }) { Text("移除规则") } },
            dismissButton = { TextButton(close) { Text("返回") } })
        return
    }
    var title by remember { mutableStateOf(old?.title.orEmpty()) }
    var kind by remember { mutableStateOf(old?.kind ?: PopupKind.NOTICE) }
    var id by remember { mutableStateOf(old?.scriptId.orEmpty()) }
    var limit by remember { mutableIntStateOf(old?.limit ?: 1) }
    val manual = kind == PopupKind.MANUAL
    val network = kind == PopupKind.NETWORK
    val options = remember(scripts,kind) { scripts.filter { it.supportsPopup(kind) } }
    val helper = options.firstOrNull { it.id == id }
    var checked by remember(title,kind,helper,limit) { mutableStateOf(false) }
    var issue by remember(title,kind,helper,limit) { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text(if (old == null) "添加弹窗规则" else "编辑弹窗规则") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                PopupKind.entries.chunked(3).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        group.forEach { type ->
                            FilterChip(selected = kind == type, onClick = {
                                if (kind != type) { kind = type; id = ""; limit = 1 }
                            },label = { Text(type.label) })
                        }
                    }
                }
                OutlinedTextField(title,{ title = it.take(40) },Modifier.fillMaxWidth(),singleLine = true,
                    label = { Text("完整弹窗标题") },
                    placeholder = { Text(when(kind) {
                        PopupKind.NOTICE -> "例如「游戏公告」"
                        PopupKind.EVENT -> "例如「限时活动」"
                        PopupKind.NETWORK -> "例如「通信エラー」"
                        PopupKind.REWARD -> "例如「获得道具」"
                        PopupKind.MANUAL -> "例如「选择服务器」"
                    }) })
                if (manual) {
                    Text("出现该标题时暂停，等待你手动处理。")
                } else {
                    Text(when(kind) {
                        PopupKind.NETWORK -> "仅允许录制一次重试或重连文字按钮。上次点击结果未明时暂停。"
                        PopupKind.REWARD -> "仅用于关闭已获得的奖励提示。领取操作请在日常脚本中单独录制并验证。"
                        else -> "先单独录制关闭弹窗的操作。一个响应脚本只应包含一次点击和必要的等待。"
                    },style=MaterialTheme.typography.bodySmall)
                    if (network) Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("每份脚本最多",Modifier.weight(1f))
                        (1..3).forEach { n -> FilterChip(limit==n,{limit=n},{Text("$n")}) }
                    }
                    if (options.isEmpty()) Text("当前没有符合条件的短脚本，可先用「人工处理」。",
                        color=MaterialTheme.colorScheme.primary)
                    else ScriptPicker("响应脚本",options,id) { id=it }
                    if (helper != null) {
                        Text(helper.steps.filter { it.enabled }.joinToString(" → ") { it.name },
                            style=MaterialTheme.typography.bodyMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked,{ checked=it })
                            Text("我已核对标题和操作，允许自动执行",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (issue.isNotBlank()) Text(issue,color=MaterialTheme.colorScheme.error)
                Text("返回上一页后点「保存」生效。",style=MaterialTheme.typography.bodySmall)
                if (old != null) TextButton(onClick = {
                    update(cfg.copy(popups=cfg.popups.filterIndexed { i,_ -> i!=index }))
                }) { Text("移除此规则",color=MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = title.trim().length>=2 && (manual || (helper!=null && checked)),onClick = {
                runCatching {
                    require(manual || (!Safety.approval(title) && !Safety.blocked(title) && !Safety.screenWarning(listOf(title)))) {
                        "该标题涉及敏感提示，请改选人工处理"
                    }
                    val rule = PopupRule(title.trim(),helper?.id.orEmpty(),old?.enabled ?: true,kind,limit,helper?.popupDigest().orEmpty())
                    val list = cfg.popups.toMutableList()
                    if (old == null) list.add(rule) else list[index] = rule
                    val draft = cfg.copy(popups=list)
                    draft.validate()
                    update(draft)
                }.onFailure { issue=it.message.orEmpty() }
            }) { Text("确定") }
        },dismissButton = { TextButton(onClick=close) { Text("取消") } })
}

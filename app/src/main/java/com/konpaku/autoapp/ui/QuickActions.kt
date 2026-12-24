package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PINNED_SCRIPT = "homeQuickScript"
private enum class Picker { PIN, TODO }

private fun AutoApp.quickReady() = !active && busy.isBlank() && !checkingDevice &&
    !configuringBatch && !preparingAlarm && draftFlow == null && screen == "今日"

@Composable
private fun <T> ChooseOne(title: String, entries: List<T>, close: () -> Unit,
                          label: (T) -> String, detail: (T) -> String, pick: (T) -> Unit) {
    AlertDialog(onDismissRequest=close, title={ Text(title) },
        text={
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)) {
                itemsIndexed(entries) { _, item ->
                    Surface(onClick={ pick(item) },color=MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.fillMaxWidth().padding(vertical=12.dp)) {
                            Text(label(item),style=MaterialTheme.typography.titleSmall)
                            Text(detail(item),style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton={ TextButton(close) { Text("取消") } })
}

/** Lives outside the scrolling list, so returning to the card can never restart a recording. */
@Composable
internal fun QuickRecording(host: AutoApp, close: () -> Unit) {
    val games = host.games
    var selected by remember { mutableStateOf(games.singleOrNull()) }
    fun open(game: Game, record: Boolean) {
        close()
        if (!host.quickReady() || game !in host.games) return
        host.editing = null
        host.open(game,record)
    }
    val game = selected
    when {
        !host.quickReady() || games.isEmpty() -> LaunchedEffect(Unit) { close() }
        game == null -> ChooseOne("选择要录制的游戏",games,close,{ it.name },
            { "${it.width} × ${it.height} · 打开并录制" }) { selected=it }
        host.needsRecordingGuide() -> RecordingGuide(host,close,{open(game,false)}) { open(game,true) }
        else -> LaunchedEffect(game) { open(game,true) }
    }
}

/** Keep the picker separate from the action. Changing a shortcut never starts playback. */
@Composable
internal fun QuickActions(host: AutoApp, ledger: LedgerSnapshot, ready: Boolean,
                          record: () -> Unit, inspect: (TaskRecord) -> Unit) {
    val games = host.games
    val scripts = host.scripts
    val flows = host.flows
    val enabled = ready && host.quickReady()
    var catalog by remember(games,scripts,flows,ledger,host.last) { mutableStateOf<QuickWork?>(null) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    var pin by remember { mutableStateOf(host.displayPrefs.getString(PINNED_SCRIPT,null)) }
    LaunchedEffect(games,scripts,flows,ledger,host.last) {
        catalog = withContext(Dispatchers.IO) {
            host.store.loadQuickWork(games,scripts,flows,ledger,host.journal()::read)
        }
    }
    fun edit(script: Script, todo: Boolean = false) {
        if (!host.quickReady() || script !in host.scripts) return
        picker = null
        if (todo) host.reviewAfterRecording = script.id
        host.openEditor(script)
    }
    val work = catalog
    val pinned = work?.choose(pin)
    val pending = work?.todos.orEmpty()
    val stopped = work?.checkpoint
    val incident = work?.incident
    if (scripts.isNotEmpty()) Surface(Modifier.widthIn(max=680.dp).fillMaxWidth(),
        shape=RoundedCornerShape(18.dp), color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal=14.dp,vertical=6.dp)) {
            if (work == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (work.scripts.isNotEmpty()) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Surface(onClick={ picker=Picker.PIN },enabled=enabled,modifier=Modifier.weight(1f)) {
                        Column(Modifier.fillMaxWidth().padding(vertical=8.dp)) {
                            Text(if (pinned == null) "选择常用脚本" else pinned.game.name + " · " + pinned.name,
                                style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(if (pinned == null) "选好后在这里一键运行" else "单独运行，不计入托管 · 点此更换",
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (pinned != null) {
                        val allowed = work.singleRun(pinned)
                        val todo = pending.any { it.script == pinned }
                        FilledTonalButton(onClick={
                            if (!host.quickReady() || pinned !in host.scripts ||
                                ledger != host.ledger.snapshot.value || games != host.games || flows != host.flows ||
                                allowed != work.singleRun(pinned)) {
                                host.notice = "脚本或任务已变化，请重新查看"
                            } else when {
                                allowed -> host.play(pinned)
                                todo -> edit(pinned,true)
                                stopped != null -> edit(stopped.first)
                                else -> host.screen = "托管"
                            }
                        },enabled=enabled) {
                            Text(when {
                                allowed -> "运行一次"
                                todo -> "先看待办"
                                stopped != null -> "核对断点"
                                else -> "核对托管"
                            })
                        }
                    }
                }
                HorizontalDivider()
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                val padding = PaddingValues(horizontal=4.dp)
                if (games.isNotEmpty()) TextButton(record,enabled=enabled,contentPadding=padding) {
                    Text("录制脚本")
                }
                if (pending.isNotEmpty()) TextButton({
                    if (pending.size == 1) edit(pending.first().script,true) else picker = Picker.TODO
                },enabled=enabled,contentPadding=padding) { Text("待办 ${pending.sumOf { it.count }}") }
                if (stopped != null || incident != null) TextButton({
                    if (stopped != null) edit(stopped.first) else incident?.let(inspect)
                },enabled=enabled,contentPadding=padding) { Text("上次中断") }
                if (pinned != null && (pending.isEmpty() || stopped == null && incident == null))
                    TextButton({edit(pinned)},enabled=enabled,contentPadding=padding) { Text("编辑脚本") }
            }
        }
    }
    val close = { picker = null }
    when (picker) {
        Picker.PIN -> ChooseOne("选择常用脚本",work?.scripts.orEmpty(),close,{ it.name },
            { it.game.name + " · ${it.steps.size} 步" }) { script ->
                if (enabled && script in host.scripts) {
                    pin = script.quickKey()
                    host.displayPrefs.edit().putString(PINNED_SCRIPT,pin).apply()
                }
                close()
            }
        Picker.TODO -> ChooseOne("录制待办",pending,close,
            { it.script.game.name + " · " + it.script.name + " · ${it.count} 条" },
            { it.first }) { edit(it.script,true) }
        null -> Unit
    }
}

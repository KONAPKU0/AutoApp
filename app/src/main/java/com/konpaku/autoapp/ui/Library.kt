package com.konpaku.autoapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.text.Normalizer
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.delay

// Normalize half-width and full-width names. Search metadata only, never captured text or images.
private fun normalizedQuery(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

internal fun gamesForQuery(games: List<Game>, query: String): List<Game> {
    val term = normalizedQuery(query)
    if (term.isEmpty()) return games
    return games.filter { normalizedQuery(it.name).contains(term) || normalizedQuery(it.pkg).contains(term) }
}

internal fun scriptsForQuery(scripts: List<Script>, query: String): List<Script> {
    val terms = Normalizer.normalize(query, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
    if (terms.isEmpty()) return scripts
    val tokens = terms.split(Regex("\\s+"))
    return scripts.filter { script ->
        val fields = listOf(script.name, script.game.name, script.game.pkg).map(::normalizedQuery)
        tokens.all { token -> fields.any { it.contains(token) } }
    }
}

internal data class TodaySummary(
    val selected: Int,
    val total: Int,
    val verified: Int,
    val failed: Int,
    val review: Int,
    val next: String,
)

/** Share the ledger's date and slot keys. Repeated slots count individually. Start-up issues are
 * actionable, but the start-up script itself is never counted as a completed daily task. */
internal fun todaySummary(
    snapshot: LedgerSnapshot, flows: List<FlowPlan>, scripts: List<Script>, time: Instant,
): TodaySummary {
    val selected = snapshot.ordered(flows).filter { it.id in snapshot.selected }
    val names = scripts.associate { it.id to it.name }
    var total = 0
    var verified = 0
    var failed = 0
    var review = 0
    var next = ""
    fun attention(state: TaskState?) {
        if (state == TaskState.FAILED) failed++
        if (state == TaskState.REVIEW) review++
    }
    for (plan in selected) {
        val day = snapshot.setting(plan.game).dateAt(time)
        val parts = plan.todaysParts(day)
        if (parts.isNotEmpty() && plan.launchId.isNotEmpty()) attention(snapshot.record(plan, day, null)?.state)
        for (part in parts) {
            val state = snapshot.record(plan, day, part)?.state
            total++
            attention(state)
            if (state == TaskState.VERIFIED) verified++
            else if (next.isEmpty()) next = plan.game.name + " · " + (names[part.scriptId] ?: "缺少脚本")
        }
    }
    return TodaySummary(selected.size, total, verified, failed, review, next)
}

@Composable
private fun TodayCard(host: AutoApp) {
    val state by host.ledger.snapshot.collectAsState()
    val now by produceState(Instant.now()) {
        while (true) {
            delay(30_000)
            value = Instant.now()
        }
    }
    val summary = remember(state, host.flows, host.scripts, now) { todaySummary(state,host.flows,host.scripts,now) }
    val colors = MaterialTheme.colorScheme
    val description = when {
        summary.review > 0 -> "有 ${summary.review} 项需核实，点此查看"
        summary.failed > 0 -> "${summary.failed} 项失败，可在托管页单独重试"
        summary.selected == 0 -> "选择流程，按顺序运行多个游戏"
        summary.total == 0 -> "已选 ${summary.selected} 个流程，今天没有启用的任务"
        summary.total == summary.verified -> "今天的任务已全部验证"
        else -> summary.next
    }
    Surface(onClick = { host.screen = "托管" }, modifier = Modifier.fillMaxWidth(),
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("今日托管", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(if (summary.total == 0) "查看托管" else "已验证 ${summary.verified} / ${summary.total} 项",
                    style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "打开托管", Modifier.size(20.dp))
            }
            if (summary.total > 0) LinearProgressIndicator(
                progress = { summary.verified.toFloat() / summary.total },
                color = colors.primary, trackColor = colors.onPrimaryContainer.copy(alpha = .13f),
                modifier = Modifier.fillMaxWidth())
            Text(description, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SearchBox(query: String, hint: String, focusOnOpen: Boolean, update: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    OutlinedTextField(query,update,modifier = Modifier.fillMaxWidth().focusRequester(focus),
        singleLine = true, shape = RoundedCornerShape(18.dp),
        leadingIcon = { Icon(Icons.Default.Search, null) },
        placeholder = { Text(hint,maxLines = 1,overflow = TextOverflow.Ellipsis) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { update("") }) {
                Icon(Icons.Default.Close, "清空搜索")
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { manager.clearFocus() }))
    if (focusOnOpen) LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
internal fun GameLibrary(host: AutoApp, configure: (Game) -> Unit) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var guide by remember { mutableStateOf<Game?>(null) }
    val list = rememberLazyListState()
    val matches = remember(host.games,query) { gamesForQuery(host.games,query) }
    fun close() { searching = false; query = "" }
    BackHandler(searching) { close() }
    LaunchedEffect(query,searching) { if (searching) list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().imePadding()) {
        if (searching) Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SearchBox(query,"搜索游戏名或包名",true) { query = it } }
            TextButton(onClick = ::close) { Text("取消") }
        }
        LazyColumn(state = list,contentPadding = PaddingValues(horizontal = 16.dp,vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!searching && host.flows.isNotEmpty()) item { TodayCard(host) }
            item {
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                    Text(if (searching) "匹配 ${matches.size} 款" else "我的游戏",
                        Modifier.weight(1f),style = MaterialTheme.typography.titleLarge,fontWeight = FontWeight.Bold)
                    if (!searching && host.games.isNotEmpty()) IconButton(onClick = { searching = true }) {
                        Icon(Icons.Default.Search, "搜索我的游戏")
                    }
                    TextButton(onClick = { host.screen = "添加游戏" }) {
                        Icon(Icons.Default.Add,null,Modifier.size(18.dp))
                        Text("添加游戏",fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (host.games.isEmpty()) item { Hint("从一款游戏开始", "先添加手机里的游戏，再演示一次你要重复的操作。") }
            else if (matches.isEmpty()) item { Hint("没有匹配的游戏", "试试名称中的几个字，或搜索应用包名。") }
            items(matches,key = { it.pkg }) { game ->
                GameCard(host,game, { configure(game) }, record = {
                    if (host.needsRecordingGuide()) guide = game
                    else {
                        host.editing = null
                        host.open(game,true)
                    }
                }) { host.play(it) }
            }
            if (!searching && host.games.isNotEmpty()) item {
                if (host.scripts.isEmpty()) Hint("第一次录制", "建议先到达游戏主页，点右侧浮标开始录制。")
                else Hint("每天跑不同的脚本", "在「流程」中添加已录好的脚本，调整顺序，分别设置执行日期。")
            }
        }
    }
    guide?.let { game ->
        RecordingGuide(host, close = { guide = null }, preview = {
            host.editing = null
            host.open(game)
        }) {
            host.editing = null
            host.open(game,true)
        }
    }
}

@Composable
internal fun ScriptLibrary(host: AutoApp, run: (Script) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val matches = remember(host.scripts,query) { scriptsForQuery(host.scripts,query) }
    LaunchedEffect(query) { if (query.isNotBlank()) list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        SearchBox(query, "搜索脚本名、游戏名或包名",false) { query = it }
        LazyColumn(state = list,contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (host.scripts.isEmpty()) item { Hint("还没有脚本", "在游戏页点「录制脚本」，演示一次你想重复的操作。") }
            else if (matches.isEmpty()) item { Hint("没有匹配的脚本", "搜索游戏名和脚本名时，可用空格分隔。") }
            items(matches,key = { it.id }) { script ->
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(script.game.name,color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium,maxLines = 1,overflow = TextOverflow.Ellipsis)
                        ScriptRow(script, host, run)
                    }
                }
            }
        }
    }
}

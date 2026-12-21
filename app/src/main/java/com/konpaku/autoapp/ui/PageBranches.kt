package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.*

@Composable
internal fun PageBranches(host: AutoApp, script: Script, close: () -> Unit) {
    var pages by remember(script) { mutableStateOf<List<SavedPage>?>(null) }
    var error by remember(script) { mutableStateOf("") }
    // An absent map entry and a deliberate skip are different choices.
    var choices by remember(script) { mutableStateOf<Map<String,Int>>(emptyMap()) }
    var confirm by remember(script) { mutableStateOf(false) }
    LaunchedEffect(script) {
        try { pages = withContext(Dispatchers.IO) { host.store.assist(script.game).pages } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "读取页面失败" }
    }
    val rules = pages.orEmpty().mapNotNull { page ->
        choices[page.name]?.let { PageRule(page, it.takeIf { n -> n >= 0 }) }
    }
    val problem = remember(script, rules) {
        runCatching { script.withPageRoutes(rules,rules.map { it.page.image }) }.exceptionOrNull()?.message
    }
    val eligible = remember(script) { script.steps.indices.filter { i ->
        val step = script.steps[i]
        step.enabled && !step.lostJump && step.onTimeout !in setOf(TimeoutAction.JUMP,TimeoutAction.SKIP_NEXT)
    } }
    val selected = rules.mapNotNull { it.index }.distinct().sorted()
    FullEditorDialog(close) {
        Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("按页面执行",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton(onClick=close) { Text("取消") }
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {
                Text("给 2 至 8 个页面绑定操作。选中的步骤须连续，将移入同一个分支。每次只执行命中页面的操作。")
                Text("连续两帧确认同一页面才继续。页面冲突或超时将暂停。",
                    style=MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
                else if (pages == null) Text("正在读取页面…")
                else if (pages.orEmpty().size < 2) Text("请在游戏预览的「页面库」里先记录至少两个页面。")
            }
            items(pages.orEmpty(),key={it.name}) { page ->
                val thumb by produceState<android.graphics.Bitmap?>(null,page) {
                    value = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeFile(host.store.file(profileAssets(script.game),page.image).path)
                    }
                }
                var open by remember { mutableStateOf(false) }
                val current = choices[page.name]
                val suggested = remember(page,script) { script.pageSuggestions(page) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(page.name,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                            thumb?.let { Image(it.asImageBitmap(),"页面图案",Modifier.sizeIn(maxWidth=120.dp,maxHeight=46.dp)) }
                        }
                        Text("图案「${page.title}」 + 文字「${page.word.text}」",style=MaterialTheme.typography.bodySmall)
                        Box {
                            OutlinedButton(onClick={ open=true }) {
                                Text(when (current) {
                                    null -> "选择已有步骤"
                                    -1 -> "→ 跳过，不操作"
                                    else -> "→ 第 ${current+1} 步 · ${script.steps[current].name}"
                                })
                            }
                            DropdownMenu(expanded=open,onDismissRequest={ open=false }) {
                                fun pick(i:Int) { choices=choices+(page.name to i); open=false }
                                DropdownMenuItem(text={ Text("跳过，不操作") },onClick={ pick(-1) })
                                for (i in (suggested + eligible).distinct()) {
                                    DropdownMenuItem(text={
                                        Text((if(i in suggested) "建议 · " else "")+"第 ${i+1} 步 · ${script.steps[i].name}")
                                    },onClick={ pick(i) })
                                }
                            }
                        }
                        if(current != null) TextButton({choices=choices-page.name}) { Text("移除此页") }
                        else if(suggested.isNotEmpty()) Text("有相关文字或可选步骤，已列在菜单前方。请核对后选择。",
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal=16.dp,vertical=8.dp)) {
            Text(problem ?: "将移动 ${selected.size} 个步骤，原位置不会再执行。",style=MaterialTheme.typography.bodySmall)
            Button(enabled=problem==null && !host.active && host.busy.isBlank(),onClick={confirm=true},
                modifier=Modifier.fillMaxWidth()) { Text("核对 ${rules.size} 个页面") }
        }
        if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("确认创建页面分支？")},
            text={ LazyColumn {
                item { Text("分支放在第 ${selected.firstOrNull()?.plus(1)} 步。动作会从原位置移入分支，已有完成检查和子步骤将保留。") }
                items(rules) { row ->
                    Text(row.page.name + " → " + (row.index?.let { "第 ${it+1} 步 · ${script.steps[it].name}" } ?: "跳过"),
                        modifier=Modifier.padding(vertical=6.dp))
                }
            } },confirmButton={TextButton(onClick={close();host.routePages(script,rules)},
                enabled=problem==null && !host.active && host.busy.isBlank()) { Text("确认移动") }},
            dismissButton={TextButton(onClick={confirm=false}) { Text("返回") }})
    }
}

@Composable
internal fun PageRouteSummary(step: Step) {
    Text("页面分支 · 未知页面超时暂停",style=MaterialTheme.typography.labelLarge)
    step.yes.forEachIndexed { i, p ->
        val index = step.pageRoutes.getOrNull(i)
        Text(p.name + " → " + (if (index == -1) "跳过" else index?.let { step.no.getOrNull(it)?.name } ?: "请检查绑定"),
            style=MaterialTheme.typography.bodySmall)
    }
}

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
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.savePageReference
import kotlinx.coroutines.*

@Composable
internal fun PageLibrary(host: AutoApp, game: Game, script: Script?, close: () -> Unit) {
    var pages by remember(game) { mutableStateOf(emptyList<SavedPage>()) }
    var picked by remember { mutableStateOf<SavedPage?>(null) }
    var remove by remember { mutableStateOf<SavedPage?>(null) }
    var finish by remember { mutableStateOf<Int?>(null) }
    var name by remember { mutableStateOf("") }
    var issue by remember { mutableStateOf("") }
    var deleted by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val page = picked
    var sampling by remember { mutableStateOf(false) }
    val ready = !sampling && !host.active && host.busy.isBlank()
    LaunchedEffect(game, ready, deleted) {
        if (ready) try { pages = withContext(Dispatchers.IO) { host.store.assist(game).pages } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "读取页面库失败" }
    }
    FullEditorDialog(close) {
        Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(page?.name ?: "页面库",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton({ if(page == null) close() else picked = null }) { Text(if(page == null) "关闭" else "返回") }
        }
        if (page != null && script != null) {
            Text("插入等待会连续核对图案「${page.title}」和附近的「${page.word.text}」。也可用作点击后的完成条件。",
                Modifier.padding(horizontal=16.dp), style=MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp)) {
                items(script.steps.size+1) { i ->
                    val step = script.steps.getOrNull(i)
                    if(step != null) Text("${i+1} · ${step.name}",style=MaterialTheme.typography.titleSmall)
                    Row {
                        TextButton(enabled=ready,onClick={ close(); host.usePage(script,page,i,false) }) {
                            Text(if(step == null) "末尾追加等待" else "在此之前等待")
                        }
                        if (step != null && step.enabled && step.kind.isTap()) {
                            TextButton(enabled=ready,onClick={ finish = i }) { Text("设为完成条件") }
                        }
                    }
                }
            }
            finish?.let { i ->
                AlertDialog(onDismissRequest={ finish=null },title={Text("更新第 ${i+1} 步完成条件？")},
                    text={Text("将以「${page.name}」替换原完成检查。请先确认此步操作前没有该页面标志。")},
                    confirmButton={ TextButton(enabled=ready,onClick={ close(); host.usePage(script,page,i,true) }) {
                        Text("应用")
                    } },dismissButton={ TextButton({ finish=null }) { Text("取消") } })
            }
        } else {
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(16.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                item {
                    Text("${game.name}  ${game.width} × ${game.height}",style=MaterialTheme.typography.titleMedium)
                    Text(if(script == null) "记录时保存局部图案和文字锚点。可另存当前整屏为模拟样图，仅在本机交叉核对，移除页面时清除。"
                        else "在游戏预览的「页面库」里记录页面。应用时复制标志，修改页面库不影响已保存的步骤。",
                        style=MaterialTheme.typography.bodySmall)
                }
                if (script == null) item {
                    OutlinedTextField(name,{ name=it.take(32) }, singleLine=true, label={Text("页面名称")},
                        modifier=Modifier.fillMaxWidth())
                    Button(enabled=ready && pages.size<40 && name.isNotBlank() && pages.none { it.name == name.trim() },
                        onClick={ issue="";host.rememberPage(name);name="" }) { Text("记录当前页面") }
                    if (!ready) Text(host.busy) else if (host.notice.isNotBlank()) Text(host.notice)
                }
                if (issue.isNotBlank()) item { Text(issue,color=MaterialTheme.colorScheme.error) }
                if (pages.isEmpty() && script != null) item { Text("还没有记录页面") }
                items(pages,key={it.name}) { saved ->
                    val icon by produceState<android.graphics.Bitmap?>(null,saved) {
                        value = withContext(Dispatchers.IO) {
                            BitmapFactory.decodeFile(host.store.file(profileAssets(game),saved.image).path)
                        }
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(saved.name,style=MaterialTheme.typography.titleMedium)
                            icon?.let { Image(it.asImageBitmap(),"页面标志",Modifier.sizeIn(maxWidth=170.dp,maxHeight=52.dp)) }
                            Text("图案「${saved.title}」和文字「${saved.word.text}」",style=MaterialTheme.typography.bodySmall)
                            Row {
                                if (script != null) TextButton(enabled=ready,onClick={ picked=saved }) { Text("应用到步骤") }
                                else TextButton(enabled=ready,onClick={
                                    sampling=true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) {
                                                savePageReference(game,saved,checkNotNull(host.link.device) { "请先连接游戏" },host.store,host.vision)
                                            }
                                            issue="已保存「${saved.name}」的模拟样图"
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { issue=e.message ?: "样图保存失败" }
                                        finally { sampling=false }
                                    }
                                }) { Text(if (sampling) "核对中" else "保存模拟样图") }
                                TextButton(enabled=ready,onClick={ remove=saved }) { Text("移除") }
                            }
                        }
                    }
                }
            }
        }
        remove?.let { target ->
            AlertDialog(onDismissRequest={ remove=null },title={ Text("移除「${target.name}」？") },
                text={Text("已应用到脚本的标志将保留。")},
                confirmButton={TextButton(enabled=ready,onClick={
                    remove=null
                    scope.launch {
                        try { withContext(Dispatchers.IO) { host.store.removePage(game,target) }; deleted++ }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { issue=e.message ?: "移除失败" }
                    }
                }) {Text("移除")}}, dismissButton={TextButton({remove=null}) {Text("取消")}})
        }
    }
}

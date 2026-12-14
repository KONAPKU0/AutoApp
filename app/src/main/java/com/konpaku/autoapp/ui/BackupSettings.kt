package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.*

private fun amount(size: Long) = if (size < 1_048_576) "${(size + 1023) / 1024} KB"
    else String.format(Locale.ROOT, "%.1f MB",size / 1048576.0)

private fun checkPicture(file: File) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path,bounds)
    require(bounds.outMimeType in setOf("image/png","image/jpeg") && bounds.outWidth in 1..2560 &&
        bounds.outHeight in 1..2560) { "图片格式或尺寸不正确" }
    val check = BitmapFactory.Options().apply { inSampleSize = 4 }
    requireNotNull(BitmapFactory.decodeFile(file.path,check)) { "图片无法解码" }.recycle()
}

private fun AutoApp.canTransfer() = !active && game == null && busy.isBlank()

@Composable internal fun BackupSettings(host: AutoApp) {
    val scope = rememberCoroutineScope()
    val archive = remember(host) { LibraryArchive(host.store,host.ledger) }
    var select by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<Pair<IncomingLibrary,ArchivePreview>?>(null) }
    var message by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    val available = host.canTransfer()
    val stats by produceState<List<AssetUsage>?>(null,host.scripts,host.flows,host.games,generation,available) {
        value = if (!available) null else withContext(Dispatchers.IO) { runCatching { archive.inventory() }.getOrNull() }
    }
    val usage = stats
    Text(if (usage == null) "可按游戏备份或导入 ZIP" else
        "${usage.sumOf { it.scripts }} 份脚本 · ${usage.sumOf { it.images }} 张图片 · ${amount(usage.sumOf { it.bytes })}",
        style=MaterialTheme.typography.bodyMedium)
    Text("备份包含原始录制、脚本、流程、游戏设置和主页弹窗。截图可能含账号信息，请妥善保存未加密的 ZIP。密钥、运行记录和历史版本不导出。",
        style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)

    fun transfer(title: String, block: suspend () -> Unit) {
        if (!host.canTransfer()) { message = "请先关闭游戏并结束当前任务"; return }
        scope.launch {
            host.busy = title
            message = ""
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val detail = e.message.orEmpty().take(120)
                message = if (detail.any { it in '\u4e00'..'\u9fff' }) detail
                    else "操作失败，请检查备份格式、文件权限和可用空间"
            } finally { host.busy = "" }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        val selected = exporting
        exporting = ""
        if (uri != null && selected.isNotEmpty()) transfer("正在导出备份") {
            withContext(Dispatchers.IO) {
                requireNotNull(host.contentResolver.openOutputStream(uri,"wt")) { "无法写入该文件" }.use {
                    archive.export(it,selected.takeUnless { pkg -> pkg == "*" })
                }
            }
            message = "已导出备份，请保管好文件"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) transfer("校验备份与图片") {
            var held: IncomingLibrary? = null
            try {
                val pending = withContext(Dispatchers.IO) {
                    requireNotNull(host.contentResolver.openInputStream(uri)) { "无法打开该文件" }.use {
                        val incoming = archive.inspect(it,::checkPicture)
                        held = incoming
                        incoming to incoming.preview(host.store)
                    }
                }
                preview = pending
                held = null
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { held?.close() }
            }
        }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Button(enabled=available && host.games.isNotEmpty(), onClick={ select = true }) { Text("导出备份") }
        OutlinedButton(enabled=available, onClick={
            open.launch(arrayOf("application/zip","application/octet-stream","application/x-zip-compressed"))
        }) { Text("导入备份") }
    }
    if (!available) Text("关闭游戏后可管理备份",style=MaterialTheme.typography.bodySmall)
    if (message.isNotBlank()) Text(message, style=MaterialTheme.typography.bodyMedium)
    if (select) {
        var target by remember { mutableStateOf("*") }
        AlertDialog(onDismissRequest={ select=false },title={ Text("选择备份范围") }, text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (listOf("*" to "全部游戏") + host.games.map { it.pkg to it.name }).forEach { (id,name) ->
                    val item = usage?.find { it.game.pkg == id }
                    Row(Modifier.fillMaxWidth().clickable { target=id }.padding(vertical=9.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(target==id,null)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(name)
                            if (item != null) Text("${item.scripts} 份脚本 · ${item.flows} 个流程 · ${item.images} 张图 · ${amount(item.bytes)}",
                                style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text("仅计算当前脚本与原始录制、主页标志引用的图片。请将文件保存到可信位置。",
                    style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={ Button(enabled=available,onClick={
            select=false
            exporting=target
            create.launch("AutoApp-${LocalDate.now()}.zip")
        }) { Text("选择位置") } },dismissButton={ TextButton(onClick={ select=false }) { Text("取消") } })
    }
    DisposableEffect(Unit) {
        onDispose {
            val pending = preview?.first
            if (pending != null) scope.launch(NonCancellable + Dispatchers.IO) { pending.close() }
        }
    }
    preview?.let { (incoming,info) ->
        val close = {
            preview = null
            scope.launch(Dispatchers.IO) { incoming.close() }
            Unit
        }
        var selected by remember(incoming) { mutableStateOf(false) }
        AlertDialog(onDismissRequest=close,title={ Text("导入预览") },text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("仅导入自己信任的备份。导入不会立即执行任何脚本。")
                info.games.forEach {
                    Text(it.game.name + " · " + it.game.pkg,style=MaterialTheme.typography.bodyMedium)
                    Text("${it.scripts} 份脚本 · ${it.flows} 个流程 · ${it.images} 张图 · ${amount(it.bytes)}",
                        style=MaterialTheme.typography.bodySmall)
                }
                Text("${info.recordings} 份原始录制 · ${info.profiles} 套主页与弹窗规则")
                Text("保留本机已有的 ${info.retainedGames} 份游戏配置、${info.retainedProfiles} 套规则和已设的刷新时间。编号冲突的 ${info.copyScripts} 份脚本、${info.copyFlows} 个流程会另存副本。")
                if (info.selected>0) Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked=selected,onCheckedChange={ selected=it })
                    Text("同时勾选备份中的 ${info.selected} 个托管流程。请留意重复任务。")
                }
            }
        },confirmButton={ Button(enabled=available,onClick={
            transfer("正在恢复备份") {
                preview = null
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { incoming.use { archive.install(it,selected) } }
                    host.editing = null
                    host.games = host.store.games()
                    host.refresh()
                    generation++
                    message = "导入完成。运行前请先核对脚本和托管顺序。"
                }
            }
        }) { Text("确认导入") } },dismissButton={ TextButton(onClick=close) { Text("取消") } })
    }
}

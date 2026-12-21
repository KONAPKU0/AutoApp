package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.engine.NoticeSample

@Composable
internal fun NoticeChoice(sample: NoticeSample, ready: Boolean, ignore: () -> Unit, accept: (Boolean) -> Unit) {
    var confirm by remember(sample) { mutableStateOf<Boolean?>(null) }
    Text("疑似临时公告「${sample.title}」", color = MaterialTheme.colorScheme.primary)
    Text("关闭后回到了原页面。已核对标题、关闭位置和返回标志。", style = MaterialTheme.typography.bodySmall)
    Row {
        TextButton({ confirm = true },enabled = ready) { Text("记住公告") }
        TextButton({ confirm = false },enabled = ready) { Text("改为可选") }
        TextButton(ignore) { Text("本次忽略") }
    }
    confirm?.let { global ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (global) "自动关闭「${sample.title}」？" else "仅修改本步骤？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val crop = remember(sample) { BitmapFactory.decodeByteArray(sample.crop,0,sample.crop.size) }
                    if (crop != null) Image(crop.asImageBitmap(),"关闭位置",Modifier.size(72.dp))
                    Text(if (global) "另存为响应脚本，同游戏同画面规格的其他脚本遇到相同标题和关闭图案时，可自动点击一次。原脚本不变，可在「主页与弹窗」停用。"
                        else "使用标题和关闭图案共同定位。等待 3 秒未找到就跳过，点击后仍需核对完成标志。")
                }
            },
            confirmButton = { TextButton({ confirm = null; accept(global) }, enabled = ready) {
                Text(if (global) "记住并启用" else "设为可选")
            } },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
    }
}

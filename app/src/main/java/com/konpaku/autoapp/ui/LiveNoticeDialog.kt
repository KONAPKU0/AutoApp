package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.engine.LiveNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun noticePicture(bytes: ByteArray, sample: Int): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null,bytes) {
        value = withContext(Dispatchers.Default) {
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)?.asImageBitmap()
        }
    }
    return image
}

@Composable
internal fun LiveNoticeDialog(host: AutoApp, demo: LiveNotice, close: () -> Unit) {
    val sample = demo.sample
    val opened = noticePicture(demo.opened,2)
    val closed = noticePicture(demo.closed,2)
    val icon = noticePicture(sample.crop,1)
    val busy = host.busy.isNotBlank()
    var attempted by remember(demo) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest={ if (!busy) close() },
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={ Text("以后也关闭「${sample.title}」？") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    if (icon != null) Image(icon,"示范的关闭图案",Modifier.size(60.dp))
                    Text("手动关闭一次 · ${demo.closeMark}\n匹配完整标题与关闭图案")
                }
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    if (opened != null) Image(opened,"关闭前的公告",Modifier.weight(1f).heightIn(max=145.dp))
                    if (closed != null) Image(closed,"返回目标页",Modifier.weight(1f).heightIn(max=145.dp))
                }
                Text("遮层已消失，连续两帧找到了第 ${demo.point.index+1} 步「${demo.destination}」。")
                Text("确认后在本机保存两张画面和关闭规则。同游戏、同规格下次启动脚本时生效，每份脚本最多关闭一次。可在「主页与弹窗」停用或移除。")
                Text("任务保持暂停。选择「仅本次」会丢弃示范。",style=MaterialTheme.typography.bodySmall)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (attempted && host.notice.isNotBlank()) Text(host.notice,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={ Button(enabled=!busy && opened!=null && closed!=null && icon!=null && host.canInsert === demo.point,
            onClick={ attempted=true; host.confirmNotice(demo,close) }) { Text("确认复用") } },
        dismissButton={ TextButton(enabled=!busy,onClick=close) { Text("仅本次") } },
    )
}

package com.konpaku.autoapp.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import kotlinx.coroutines.delay

/** In the controls layer, so choosing an option never injects a game touch. */
@Composable
internal fun RecordingHint(host: AutoApp, modifier: Modifier = Modifier) {
    val advisor = host.recorder?.advisor ?: return
    val pending by advisor.prompt.collectAsState()
    val hint = pending ?: return
    LaunchedEffect(hint) {
        delay(6_500)
        advisor.expire(hint)
    }
    Surface(
        modifier.widthIn(max = 440.dp).padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClickLabel = "忽略提示") { advisor.choose(hint, null) },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Text("第 ${hint.index + 1} 步 · ${hint.detail}", Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row {
                Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState())) {
                    hint.choices.forEach { choice ->
                        TextButton(onClick = { advisor.choose(hint, choice) }) {
                            Text(choice.caption, Modifier.widthIn(max = 160.dp), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (advisor.autoCollects(hint)) {
                    TextButton(onClick = { advisor.choose(hint, null) }) { Text("忽略") }
                }
                TextButton(onClick = {
                    if (advisor.defer(hint)) {
                        Toast.makeText(host, "第 ${hint.index + 1} 步已加入录后检查", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("稍后处理") }
            }
        }
    }
}

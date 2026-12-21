package com.konpaku.autoapp.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*

@Composable
internal fun StepFinder(script:Script,ready:Boolean,close:()->Unit,open:(StepAddress)->Unit) {
    val all=remember(script) { script.stepIndex() }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(StepFilter.ALL) }
    val rows=remember(all,query,filter) { all.filter { it.matches(query,filter) } }
    val list=rememberLazyListState()
    LaunchedEffect(filter,query) { list.scrollToItem(0) }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp)) {
            Text("找步骤 · ${rows.size} / ${all.size}", Modifier.weight(1f).padding(vertical=12.dp),
                style=MaterialTheme.typography.titleMedium)
            TextButton(onClick=close) { Text("完成") }
        }
        OutlinedTextField(query,{query=it.take(100)},singleLine=true,
            label={Text("名称、识别文字或 #步号")},modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            StepFilter.entries.forEach { f -> FilterChip(filter==f,{filter=f},{ Text(f.title) }) }
        }
        if(rows.isEmpty()) Text("没有符合条件的步骤",Modifier.padding(16.dp))
        LazyColumn(state=list,modifier=Modifier.weight(1f)) {
            items(rows) { item ->
                ListItem(headlineContent={ Text(item.name) },
                    supportingContent={ Text(item.path + when {
                        item.disabled -> " · 已停用"
                        item.deferred -> " · 待处理"
                        item.missing -> " · 缺完成检查"
                        else -> ""
                    }) },
                    trailingContent={ TextButton(enabled=ready,onClick={open(item.at)}) { Text("编辑") } })
                HorizontalDivider()
            }
        }
    }
}

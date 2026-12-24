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
internal fun StepFinder(script:Script,ready:Boolean,initial:StepFilter,close:()->Unit,open:(StepAddress)->Unit) {
    val all=remember(script) { script.stepIndex() }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(initial) }
    var cursor by rememberSaveable(script.id,query,filter) { mutableStateOf<StepAddress?>(null) }
    val rows=remember(all,query,filter) { all.filter { it.matches(query,filter) } }
    val next=remember(all,rows,cursor) { all.nextMatch(cursor,rows.mapTo(mutableSetOf()) { it.at }) }
    fun edit(at:StepAddress) {
        cursor=at
        open(at)
    }
    val list=rememberLazyListState()
    LaunchedEffect(filter,query,cursor,rows) {
        if (rows.isNotEmpty()) {
            val anchor=rows.indexOfFirst { it.at==cursor }.takeIf { it>=0 }
                ?: rows.indexOfFirst { it.at==next }.coerceAtLeast(0)
            list.scrollToItem(anchor)
        }
    }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp)) {
            Text("找步骤 · ${rows.size} / ${all.size}", Modifier.weight(1f).padding(vertical=12.dp),
                style=MaterialTheme.typography.titleMedium)
            if(next!=null) TextButton(enabled=ready,onClick={ edit(next) }) {
                Text(if (cursor==null) "从首项编辑" else "下一匹配项")
            }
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
            items(rows,key={it.at}) { item ->
                ListItem(headlineContent={ Text(item.name) },
                    supportingContent={ Text((if(item.at==cursor) "上次查看 · " else "") + item.path + when {
                        item.disabled -> " · 已停用"
                        item.deferred -> " · 待处理"
                        item.missing -> " · 缺完成检查"
                        else -> ""
                    }) },
                    trailingContent={ TextButton(enabled=ready,onClick={edit(item.at)}) { Text("编辑") } })
                HorizontalDivider()
            }
        }
    }
}

package com.konpaku.autoapp.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*
import java.time.LocalDate

internal fun resetLabel(day: Int): String = if (day in 1..7) "每周${"一二三四五六日"[day-1]}重置" else "每日重置"

internal fun FlowPart.conditionLabel(plan: FlowPlan): String {
    val dependency = if (requiresId.isEmpty()) "" else {
        val index = plan.parts.indexOfFirst { it.id == requiresId }
        if (index < 0) "前置任务已移除" else "待第 ${index + 1} 项验证"
    }
    val weekly = if (weeklyReset > 0) resetLabel(weeklyReset) else ""
    return listOf(weekly, calendar.detail(), dependency).filter(String::isNotEmpty).joinToString(" · ")
}

@Composable
private fun DateField(label: String, value: String, today: LocalDate, update: (String) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = {
            val date = runCatching { LocalDate.parse(value) }.getOrDefault(today)
            DatePickerDialog(context, { _, year, month, day ->
                update(LocalDate.of(year, month + 1, day).toString())
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }) { Text(value.ifEmpty { "不限" }) }
        if (value.isNotEmpty()) TextButton(onClick = { update("") },
            contentPadding = PaddingValues(horizontal = 3.dp)) { Text("清除") }
    }
}

@Composable
internal fun FlowConditions(
    part: FlowPart, plan: FlowPlan, scripts: Map<String, Script>, today: LocalDate,
    onChange: (FlowPart) -> Unit,
) {
    var expanded by remember(part.id) { mutableStateOf(part.calendar != FlowCalendar() || part.requiresId.isNotEmpty() || part.weeklyReset != 0) }
    val earlier = plan.parts.takeWhile { it.id != part.id }
    val calendar = part.calendar
    var days by remember(part.id) { mutableStateOf(calendar.monthDays.sorted().joinToString("、")) }
    var interval by remember(part.id) { mutableStateOf(if (calendar.interval == 1) "" else calendar.interval.toString()) }
    fun update(value: FlowCalendar) { onChange(part.copy(calendar = value)) }
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("日期与前置任务", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
    }
    if (expanded) {
        var resetMenu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { resetMenu = true }) { Text("完成进度 · " + resetLabel(part.weeklyReset)) }
            DropdownMenu(expanded = resetMenu, onDismissRequest = { resetMenu = false }) {
                for (day in 0..7) {
                    DropdownMenuItem(text = { Text(resetLabel(day)) }, onClick = {
                        resetMenu = false
                        onChange(part.copy(weeklyReset = day))
                    })
                }
            }
        }
        if (part.weeklyReset != 0) {
            Text("本周验证完成后，继续未完成会跳过此项。运行全部或直接运行流程仍会执行。",
                style = MaterialTheme.typography.bodySmall)
        }
        Text("所有条件都要满足。日期按游戏刷新时间计算，含首尾两天。",
            style = MaterialTheme.typography.bodySmall)
        DateField("开始", calendar.start, today) { update(calendar.copy(start = it)) }
        DateField("结束", calendar.end, today) { update(calendar.copy(end = it)) }
        OutlinedTextField(days, {
            days = it
            update(calendar.copy(monthDays = parseMonthDays(it) ?: setOf(0)))
        }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("每月几号") },
            placeholder = { Text("例如 1、15、31") }, isError = parseMonthDays(days) == null)
        Text("留空表示不限，当月没有的日期会跳过。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(interval, {
            interval = it.filter { c -> c in '0'..'9' }
            update(calendar.copy(interval = if (interval.isBlank()) 1 else interval.toIntOrNull() ?: 0))
        }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("每隔多少天运行一次") },
            placeholder = { Text("默认每天") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (calendar.interval > 1) {
            Text("从开始日期算起，每 ${calendar.interval} 天一次。", style = MaterialTheme.typography.bodySmall)
            if (calendar.start.isEmpty()) TextButton(onClick = { update(calendar.copy(start = today.toString())) }) {
                Text("从今天开始")
            }
        }
        if (earlier.isNotEmpty() || part.requiresId.isNotEmpty()) {
            var menu by remember { mutableStateOf(false) }
            fun label(row: FlowPart): String = "第 ${earlier.indexOf(row) + 1} 项 · " +
                (scripts[row.scriptId]?.name ?: "脚本已移除")
            Text("前置任务", fontWeight = FontWeight.SemiBold)
            Box {
                OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (part.requiresId.isEmpty()) "不指定" else
                        earlier.find { it.id == part.requiresId }?.let(::label) ?: "前置位置无效，点此修改")
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("不指定") }, onClick = {
                        onChange(part.copy(requiresId = "")); menu = false
                    })
                    earlier.forEach { row ->
                        DropdownMenuItem(text = { Text(label(row)) }, onClick = {
                            onChange(part.copy(requiresId = row.id)); menu = false
                        })
                    }
                }
            }
            Text("仅当前置任务当天启用且结果已验证时运行。停用前置任务也会跳过此项。",
                style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = {
            days = ""
            interval = ""
            onChange(part.copy(calendar = FlowCalendar(), requiresId = ""))
        }) { Text("清除日期和前置条件") }
    } else {
        val detail = part.conditionLabel(plan)
        Text(detail.ifBlank { "可选每月日期、活动期限、间隔天数或前置任务。" },
            style = MaterialTheme.typography.bodySmall)
    }
}

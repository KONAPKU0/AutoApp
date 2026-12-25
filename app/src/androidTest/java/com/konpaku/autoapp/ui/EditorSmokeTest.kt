package com.konpaku.autoapp.ui

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.MainActivity
import com.konpaku.autoapp.data.*
import org.junit.Test

/** Exercise the actual Compose dialogs with synthetic scripts. No playback. */
class EditorSmokeTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app = test.targetContext.applicationContext as AutoApp

    private fun node(label: String, click: Boolean = true, scroll: Boolean = false) {
        val deadline = SystemClock.uptimeMillis() + 8000
        val automation = test.uiAutomation
        var nodes = 0
        val visible = mutableListOf<String>()
        var scroller: AccessibilityNodeInfo? = null
        fun find(item: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
            if (depth > 32 || ++nodes > 800) return null
            val text = item.text?.toString().orEmpty()
            if (text.isNotEmpty()) {
                val rect = android.graphics.Rect().also { item.getBoundsInScreen(it) }
                val known = listOf("示例按钮", "编辑", "集中检查", "全部", "需核对", "稍后处理", "关闭",
                    "正在更新", "已处理", "查看全部", "完成标志", "重新检查", "缺少", "保存", "取消", "待验证", "无")
                    .firstOrNull { it in text } ?: "*"
                visible += "$known@${rect.top}-${rect.bottom}" + if (item.isVisibleToUser) "" else "(hidden)"
            }
            if (item.isScrollable && item.isVisibleToUser && scroller == null) scroller = item
            if (item.isVisibleToUser && (item.text?.toString() == label ||
                    item.contentDescription?.toString() == label || item.hintText?.toString() == label)) {
                if (!click) return item
                var button: AccessibilityNodeInfo? = item
                while (button != null && !button.isClickable) button = button.parent
                if (button?.isEnabled == true) return button
            }
            for (index in 0 until item.childCount) {
                val child = item.getChild(index) ?: continue
                find(child,depth+1)?.let { return it }
            }
            return null
        }
        do {
            if (nodes > 0 && android.os.Build.VERSION.SDK_INT >= 34) automation.clearCache()
            nodes = 0
            visible.clear()
            scroller = null
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() == app.packageName) {
                val item = find(root)
                if (item != null && !click) return
                if (item != null && item.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    SystemClock.sleep(350)
                    test.waitForIdleSync()
                    return
                }
                if (scroll && item == null) scroller?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            SystemClock.sleep(180)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Editor control unavailable: $label, screen=${app.screen}, nodes=$nodes, busy=${app.busy}, controls=$visible")
    }

    private fun launch() {
        check(!app.active && app.busy.isBlank())
        // A long headless suite may leave the test process in the background. Launch only
        // our own activity through the instrumentation runner and wait for it to draw.
        val component = app.packageName + "/" + MainActivity::class.java.name
        val result = test.uiAutomation.executeShellCommand("am start -W -n $component")
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        test.waitForIdleSync()
    }

    @Test fun todayNavigationAndLayoutsNeverChangeQueueSelection() {
        val previous = app.screen
        val edited = app.editing
        val simple = app.simpleHome
        val hadPreference = app.displayPrefs.contains("simpleHome")
        val ledger = app.ledger.snapshot.value
        check(!app.active && app.busy.isBlank() && app.draftFlow == null)
        launch()
        try {
            test.runOnMainSync { app.chooseHome(true) }
            node("今日日常",false)
            node("执行报告",scroll=true)
            node("执行记录",false)
            node("返回")
            node("今日日常",false)
            node("设置")
            node("专业模式")
            node("我的游戏",false)
            check(!app.simpleHome && app.screen == "游戏")
            node("设置")
            node("极简模式")
            node("今日日常",false)
            check(app.simpleHome && app.screen == "今日")
            node("托管")
            node("今日托管",false)
            node("今日")
            node("今日日常",false)
            check(!app.active && app.ledger.snapshot.value == ledger)
        } finally {
            test.runOnMainSync {
                app.chooseHome(simple)
                if (!hadPreference) app.displayPrefs.edit().remove("simpleHome").apply()
                app.editing = edited
                app.screen = previous
            }
        }
    }

    @Test fun inspectTrendWindowsWithoutStartingOrEditingAnyTask() {
        val previous=app.screen
        val ledger=app.ledger.snapshot.value
        launch()
        try {
            test.runOnMainSync { app.screen="执行报告" }
            // Both controls are in the first card. Scrolling a stale accessibility
            // tree while the expanded list is recomposing can skip this entire card.
            node("查看趋势")
            node("近 30 天")
            node("长期验收 · 近 30 天",click=false)
            node("近 7 天")
            node("长期验收 · 近 7 天",click=false)
            node("收起")
            check(!app.active && app.ledger.snapshot.value==ledger)
        } finally {
            test.runOnMainSync { app.screen=previous }
        }
    }

    @Test fun todayTodoShortcutOpensTheRecordingReviewWithoutStartingAQueue() {
        val demo = Script(Game("test.local.quickreview","示例"),"合成待办",listOf(
            Step("示例按钮",Kind.TAP_TEXT,x=90,y=45,text="Menu",outcome=Outcome(text="Inbox"),
                reviewHint=ReviewHint("检查示例菜单"))))
        val previous=app.screen
        val simple=app.simpleHome
        val hadPreference=app.displayPrefs.contains("simpleHome")
        val scripts=app.scripts
        val edited=app.editing
        val review=app.reviewAfterRecording
        val ledger=app.ledger.snapshot.value
        check(app.draftFlow==null && !app.active && app.busy.isBlank())
        launch()
        try {
            test.runOnMainSync {
                app.chooseHome(true)
                app.scripts=listOf(demo)
                app.screen="今日"
            }
            // The top shortcut loads its catalog asynchronously. Scrolling
            // away before that job completes disposes the lazy item and cancels it.
            node("待办 1")
            node("检查示例菜单",false)
            check(app.editing==demo && app.screen=="编辑")
            node("关闭")
            node("统一目标库",scroll=true)
            node("关闭")
            check(!app.active && app.ledger.snapshot.value==ledger)
        } finally {
            test.runOnMainSync {
                app.reviewAfterRecording=review
                app.scripts=scripts
                app.chooseHome(simple)
                if (!hadPreference) app.displayPrefs.edit().remove("simpleHome").apply()
                app.editing=edited
                app.screen=previous
            }
        }
    }

    @Test fun stabilityAndGroupToolsStayOnTheSyntheticScript() {
        val script = Script(Game("test.local.reviewtools", "Test"), "复测工具",
            listOf(Step("检查页面",Kind.WAIT_TEXT,text="Tasks")))
        val group = script.copy(id=java.util.UUID.randomUUID().toString(),name="测试公共组",shared=true)
        val previous = app.screen
        val edited = app.editing
        launch()
        try {
            app.store.save(script)
            app.store.save(group)
            val stats = Stability(app.store,script,0)
            stats.record(script.steps.first(), AttemptResult.VERIFIED, 600)
            stats.record(script.steps.first(), AttemptResult.TARGET_MISS, 5000)
            test.runOnMainSync { app.refresh(); app.openEditor(script) }
            node("重新分析、历史与更多",scroll = true)
            node("运行稳定性与更新检查",scroll = true)
            node("验证通过 1/2 · 50%",false)
            node("复测 1 个待核对步骤", false)
            node("关闭")
            node("引用公共步骤",scroll = true)
            node("测试公共组",false)
            node("选择")
            node("插入引用")
            val end = SystemClock.uptimeMillis()+5000
            while (app.editing?.usesGroup(group.id) != true && SystemClock.uptimeMillis() < end)
                SystemClock.sleep(80)
            check(app.editing?.id == script.id && app.editing?.usesGroup(group.id) == true)
            check(!app.active)
        } finally {
            test.runOnMainSync { app.editing = edited; app.screen = previous }
            app.store.delete(script)
            app.store.delete(group)
            test.runOnMainSync { app.refresh() }
        }
    }

    @Test fun returnToReviewAfterCancelAndSaveAndResolveAfterReopening() {
        val choice = ReviewChoice("包含「代行」", Region(10, 10, 150, 90), text = "代行", fuzzy = true)
        val demo = Script(Game("test.local", "Demo"), "测试待办", listOf(
            Step("示例按钮", Kind.TAP_TEXT, x = 60, y = 45, text = "代行40", outcome = Outcome(text = "Inbox"),
                reviewHint = ReviewHint("录制时发现可变文字", listOf(choice)))))
        val previous = app.screen
        val edited = app.editing
        val draft = app.draftFlow
        val plan = FlowPlan(demo.game, "测试流程", parts = listOf(FlowPart(demo.id)))
        launch()
        try {
            app.store.save(demo)
            test.runOnMainSync {
                app.refresh()
                app.draftFlow = plan
                app.screen = "编排流程"
                app.renameRecorded = demo.id
            }
            node("保留原名")
            if (!app.assistant.options.review) {
                test.runOnMainSync { app.openEditor(demo) }
                node("集中检查 · 待办 1")
            }
            node("录制时发现可变文字", false)
            node("编辑")
            node("取消")
            node("稍后处理 1", false)
            node("编辑")
            node("删除步骤", scroll = true)
            node("取消")
            node("录制时发现可变文字", false)
            node("编辑")
            node("保存")
            node("录制时发现可变文字", false)
            node("关闭")
            check(app.screen == "编排流程" && app.draftFlow == plan)
            val saved = app.store.scripts().single { it.id == demo.id }
            check(saved.steps.single().manual && saved.steps.single().reviewHint != null)
            test.runOnMainSync { app.draftFlow = null; app.openEditor(saved) }
            node("集中检查 · 待办 1")
            node("包含「代行」")
            node("已处理全部待办", false)
            val changed = app.store.scripts().single { it.id == demo.id }.steps.single()
            check(changed.reviewHint == null && changed.text == "代行" && changed.fuzzy)
            node("查看全部步骤")
            node("需核对 1")
            node("1 · 示例按钮", false)
            node("编辑")
            node("保存")
            node("需核对 1", false)
            node("关闭")
            check(!app.active && app.screen == "编辑")
        } finally {
            test.runOnMainSync {
                app.renameRecorded = null
                app.reviewAfterRecording = null
                app.draftFlow = draft
                app.editing = edited
                app.screen = previous
            }
            app.store.delete(demo)
            test.runOnMainSync { app.refresh() }
        }
    }

    private fun withScript(script: Script, actions: () -> Unit) {
        val previous = app.screen
        val edited = app.editing
        launch()
        try {
            app.store.save(script)
            test.runOnMainSync { app.refresh(); app.openEditor(script) }
            actions()
            check(!app.active)
        } finally {
            test.runOnMainSync { app.editing = edited; app.screen = previous }
            app.store.delete(script)
            test.runOnMainSync { app.refresh() }
        }
    }

    @Test fun priorityReviewOpensTheMissingResultFirstAndReturnsFromSimulation() {
        val sample = Script(Game("example.review.priority", "Demo"), "优先队列", listOf(
            Step("入口", Kind.WAIT_TEXT, text = "Home"),
            Step("打开", Kind.TAP_TEXT, x = 42, y = 32, text = "Menu")))
        withScript(sample) {
            node("集中检查", scroll = true)
            node("优先修复 2", false)
            node("优先处理")
            node("编辑第 2 步", false)
            node("取消")
            node("处理下一项")
            node("编辑第 1 步", false)
            node("取消")
            node("离线试跑")
            node("脚本健康报告", false)
            node("关闭")
            node("优先修复 2", false)
            node("关闭")
            check(app.editing == sample && !app.active && !app.store.file(sample, "history.txt").exists())
        }
    }

    @Test fun simulationStaysOfflineAndReturnsAfterOpeningAStep() {
        val script = Script(Game("example.simulation.editor","Demo"),"模拟检查",
            listOf(Step("等待示例",Kind.WAIT_TEXT,text="Menu")))
        withScript(script) {
            node("重新分析、历史与更多",scroll=true)
            node("模拟运行与历史回测",scroll=true)
            node("脚本健康报告",false)
            node("页面关系",scroll=true)
            node("识别出 0 个页面 · 0 项有画面依据",false)
            node("全部 1")
            node("编辑这一步",scroll=true)
            node("取消")
            node("重新模拟")
            node("脚本健康报告",false)
            node("关闭")
            check(app.screen=="编辑" && app.editing==script && !app.active)
            check(!app.store.file(script,"history.txt").exists())
        }
    }

    @Test fun reviewAndFinderShortcutsKeepContextAndNeverPlay() {
        val tap=Step("入口",Kind.TAP_TEXT,text="Open",x=60,y=45,
            outcome=Outcome("Inbox"),reviewHint=ReviewHint("待复核目标"))
        val other=tap.copy(name="返回",text="Back",outcome=Outcome("Home"))
        val script=Script(Game("example.review.shortcuts","Demo"),"连续复核",listOf(tap,other))
        withScript(script) {
            node("集中检查 · 待办 2")
            node("开始核对")
            node("编辑第 1 步",false)
            node("取消")
            node("离线试跑")
            node("脚本健康报告",false)
            node("关闭")
            node("稍后处理 2",false)
            node("核对下一项")
            node("编辑第 2 步",false)
            node("取消")
            node("关闭")
            node("找步骤")
            node("待处理")
            node("从首项编辑")
            node("编辑第 1 步",false)
            node("取消")
            node("下一匹配项")
            node("编辑第 2 步",false)
            node("取消")
            node("完成")
            check(app.screen=="编辑" && app.editing==script && !app.active)
            check(app.store.scripts().single { it.id==script.id } == script)
        }
    }

    @Test fun findAndReturnToANestedPendingStep() {
        val child=Step("待看入口",Kind.TAP_TEXT,text="Open",x=55,y=45,outcome=Outcome("Opened"),
            reviewHint=ReviewHint("标记"))
        val script=Script(Game("example.find","Demo"),"查找",listOf(
            Step("条件",Kind.IF,text="Menu",otherwiseText="Other",yes=listOf(child))))
        withScript(script) {
            node("找步骤",scroll=true)
            node("待处理")
            node("待看入口",false)
            node("编辑")
            node("取消")
            node("待看入口",false)
            node("完成")
            check(app.screen=="编辑" && app.editing==script && !app.active)
        }
    }

    @Test fun saveNextMovesBetweenBranchesAndBackToThePendingList() {
        val step = Step("子按钮", Kind.TAP_TEXT, x = 70, y = 45, text = "Go",
            outcome = Outcome(text = "Inbox"), reviewHint = ReviewHint("检查此处"))
        val branch = Step("入口", Kind.IF, text = "Menu", otherwiseText = "Other",
            yes = listOf(step), no = listOf(Step("重复", Kind.LOOP, yes = listOf(step))))
        val script = Script(Game("test.local", "Demo"), "连续检查", listOf(branch))
        withScript(script) {
            node("集中检查 · 待办 2")
            node("编辑")
            node("编辑第 1 步 › 匹配 · 第 1 步", false)
            node("保存并处理下一项")
            node("编辑第 1 步 › 否则 · 第 1 步 › 循环 · 第 1 步", false)
            val midway = app.store.scripts().single { it.id == script.id }
            check(midway.steps.single().yes.single().reviewHint == null && midway.deferredReviews().size == 1)
            node("保存并完成此项")
            node("已处理全部待办", false)
            node("关闭")
            val saved = app.store.scripts().single { it.id == script.id }
            check(saved.deferredReviews().isEmpty() && saved.steps.single().no.single().yes.single().manual)
        }
    }

    @Test fun chooseAForwardDestinationAndPersistIt() {
        val script = Script(Game("test.local", "Demo"), "超时跳转", listOf(
            Step("公告", Kind.WAIT_TEXT, text = "Note"),
            Step("确认", Kind.TAP_TEXT, text = "OK"), Step("核对主页", Kind.WAIT_TEXT, text = "Home")))
        withScript(script) {
            node("第 1 步更多操作", scroll = true)
            node("超时处理")
            node("遵循脚本设置")
            node("跳转至指定步骤")
            node("选择跳转目标")
            node("第 3 步「核对主页」")
            node("保存")
            node("第 1 步更多操作", false)
            val first = app.store.scripts().single { it.id == script.id }.steps.first()
            check(first.onTimeout == TimeoutAction.JUMP && first.jumpBy == 2)
        }
    }

    @Test fun inspectEditorWithoutDispatching() {
        val demo = Script(Game("test.local","Demo"),"示例",listOf(
            Step("示例按钮", Kind.TAP_TEXT,text="Menu",outcome=Outcome(text="Inbox"))))
        val previous = app.screen
        val edited = app.editing
        launch()
        try {
            test.runOnMainSync { app.openEditor(demo) }
            node("多选与粘贴")
            node("复制",false)
            node("全选")
            node("批量试识别")
            node("示例 · 1 / 1 步", false)
            node("重新识别此步")
            node("没有对应的录制画面，请选择同分辨率的完整游戏截图。", false)
            node("返回")
            node("取消")
            node("关闭")
            node("选中 1 / 1", false)
            node("关闭")
            node("断点调试")
            node("开始调试",false)
            node("取消")
            node("集中检查")
            node("重新检查",false)
            node("关闭")
            node("第 1 步更多操作", scroll = true)
            node("超时处理")
            node("可选步骤")
            node("3000",false)
            node("跳过当前步骤",false)
            node("可选步骤")
            node("15000",false)
            node("遵循脚本设置")
            node("跳过当前及后续 N 步")
            node("额外跳过的步数",false)
            node("取消")
            node("示例按钮")
            node("对照录制、实跑与失败画面",false)
            node("如何识别")
            node("点击目标",false,scroll = true)
            node("看图选字", false, scroll = true)
            node("取消")
            check(!app.active && app.editing == demo)
        } finally {
            test.runOnMainSync { app.editing = edited; app.screen = previous }
        }
    }
}

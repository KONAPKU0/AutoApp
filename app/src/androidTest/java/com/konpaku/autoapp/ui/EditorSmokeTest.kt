package com.konpaku.autoapp.ui

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.MainActivity
import com.konpaku.autoapp.data.*
import org.junit.Test

/** Exercise the actual Compose dialogs on an in-memory script. No playback or file writes. */
class EditorSmokeTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app = test.targetContext.applicationContext as AutoApp

    private fun node(label: String, click: Boolean = true) {
        val deadline = SystemClock.uptimeMillis() + 8000
        val automation = test.uiAutomation
        var nodes = 0
        fun find(item: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
            if (depth > 32 || ++nodes > 800) return null
            if (item.isVisibleToUser && (item.text?.toString() == label ||
                    item.contentDescription?.toString() == label || item.hintText?.toString() == label)) return item
            for (index in 0 until item.childCount) {
                val child = item.getChild(index) ?: continue
                find(child,depth+1)?.let { return it }
            }
            return null
        }
        do {
            nodes = 0
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() == app.packageName) {
                var item = find(root)
                if (item != null && !click) return
                while (item != null && !item.isClickable) item = item.parent
                if (item != null && item.isEnabled && item.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    SystemClock.sleep(350)
                    return
                }
            }
            SystemClock.sleep(180)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Editor control unavailable: $label, screen=${app.screen}, nodes=$nodes")
    }

    @Test fun inspectEditorWithoutDispatching() {
        val demo = Script(Game("test.local","Demo"),"示例",listOf(
            Step("示例按钮", Kind.TAP_TEXT,text="Menu",outcome=Outcome(text="Inbox"))))
        val previous = app.screen
        val edited = app.editing
        check(!app.active)
        // A long headless suite may leave the test process in the background. Launch only
        // our own activity through the instrumentation runner and wait for it to draw.
        val component = app.packageName + "/" + MainActivity::class.java.name
        val result = test.uiAutomation.executeShellCommand("am start -W -n $component")
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        test.waitForIdleSync()
        try {
            test.runOnMainSync { app.openEditor(demo) }
            node("多选与粘贴")
            node("复制",false)
            node("关闭")
            node("断点调试")
            node("开始调试",false)
            node("取消")
            node("集中检查")
            node("重新检查",false)
            node("关闭")
            node("第 1 步更多操作")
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
            node("看图选字",false)
            node("取消")
            check(!app.active && app.editing == demo)
        } finally {
            test.runOnMainSync { app.editing = edited; app.screen = previous }
        }
    }
}

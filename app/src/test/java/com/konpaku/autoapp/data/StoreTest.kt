package com.konpaku.autoapp.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val game = Game("com.example.game", "示例")
    private val first = Script(game, "錄製", listOf(Step("按鈕", Kind.TAP_TEXT, text = "任務")))

    @Test fun reloadKeepsEditedAndRawVersionsSeparate() {
        val store = Store(temporary.root)
        store.saveGames(listOf(game, game.copy(name = "另一个名称")))
        store.saveRaw(first)
        val edited = first.copy(name = "新的名稱")
        store.save(edited)
        store.recordResult(edited, "已完成")
        val reload = Store(temporary.root)
        assertEquals(listOf(game), reload.games())
        assertEquals(listOf(edited), reload.scripts())
        assertEquals(first, reload.raw(edited))
        assertEquals("已完成", reload.lastResult(first))
        reload.delete(edited)
        assertEquals(emptyList<Script>(), reload.scripts())
        assertNull(reload.raw(edited))
    }

    @Test fun invalidPathsOrFutureVersionsAreRejected() {
        val store = Store(temporary.root)
        assertThrows(IllegalArgumentException::class.java) { store.file(first, "../file") }
        assertThrows(IllegalArgumentException::class.java) { store.file(first, "..\\file") }
        assertThrows(IllegalArgumentException::class.java) { store.delete(first.copy(id = "..")) }
        assertThrows(IllegalArgumentException::class.java) { store.save(first.copy(version = 99)) }
        store.save(first)
        store.file(first.copy(id = "broken"), "script.json").writeText("{")
        assertEquals(listOf(first), store.scripts())
    }
}

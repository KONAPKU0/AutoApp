package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.canCalibrateIcon
import com.konpaku.autoapp.vision.iconBoxes
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IconMemoryTest {
    @Test fun keepsLatestAndContrastingSamplesRatherThanRecentDuplicates() {
        fun choose(vararg values: Int) = representativeIcons(values.map { intArrayOf(it,it,it) })
        assertEquals(listOf(0),choose(100,99,98))
        assertEquals(listOf(0,3,2),choose(101,99,50,255))
        assertEquals(listOf(0,2),choose(250,252,10,12))
    }
    @get:Rule val tmp = TemporaryFolder()
    private val game = Game("example.icons", "Demo")
    private val mask = Enhancement(weighted = true, mask = MaskGrid.empty.rectangle(.05f, .05f, .2f, .1f).encode())
    private val step = Step("图标", Kind.TAP_IMAGE, x = 88, y = 45, image = "icon.png", before = "before.jpg",
        templateBox = Region(48, 24, 132, 84), region = Region(16, 6, 170, 100), outcome = Outcome(text = "Inbox"))
    private val script = Script(game, "Demo", listOf(step))

    @Test fun rotatesSamplesWithoutTouchingTheScriptOrSharingAcrossRules() {
        val store = Store(tmp.newFolder())
        assertTrue(store.iconSamples(script, step).isEmpty())
        assertNull(store.recalledIcon(script, step))
        assertFalse(store.iconDirectory(script).exists())
        store.save(script)
        repeat(4) { i ->
            store.rememberIcon(script, step, byteArrayOf(i.toByte()), mask)
            store.iconSamples(script, step).first { it.readBytes().first().toInt() == i }
                .setLastModified(10000000L + i * 1000)
        }
        val again = Store(store.root)
        assertEquals(listOf(3,2), again.iconSamples(script,step).map { it.readBytes().first().toInt() })
        assertEquals(mask, again.recalledIcon(script, step.copy(name = "改名")))
        assertNull(again.recalledIcon(script, step.copy(x = 96)))
        assertNull(again.recalledIcon(script, step.copy(threshold = .93f)))
        assertNull(again.recalledIcon(script, step.copy(enhance = Enhancement(autoMaskDisabled = true))))
        assertNull(again.recalledIcon(script.copy(id = "other"), step))
        assertEquals(script, again.scripts().single())
        again.clearIconMemory(script)
        assertTrue(again.iconSamples(script, step).isEmpty())
        assertNull(again.recalledIcon(script, step))
    }

    @Test fun excludesUnverifiedRiskyAndHandMaskedActions() {
        assertTrue(step.canCalibrateIcon())
        assertTrue(step.copy(enhance = mask).canCalibrateIcon())
        for (unsafe in listOf(step.copy(verifyResult = false), step.copy(outcome = null),
            step.copy(kind = Kind.IF), step.copy(kind = Kind.WAIT_IMAGE), step.copy(name = "领取奖励"),
            step.copy(text = "购买"), step.copy(otherwiseText = "Done"), step.copy(templateBox = null),
            step.copy(enhance = mask.copy(weighted = false)), step.copy(enhance = mask.copy(autoMaskDisabled = true))))
            assertFalse(unsafe.canCalibrateIcon())
    }

    @Test fun varyingCropSizesPreserveOffCentreTouchesAndStayInsideTheScreen() {
        for ((x,y) in listOf(0 to 0, 1279 to 719, 3 to 658, 544 to 310)) {
            val boxes = iconBoxes(1280,720,x,y)
            assertEquals(4, boxes.size)
            assertTrue(boxes.all { it.left >= 0 && it.top >= 0 && it.right <= 1280 && it.bottom <= 720 &&
                x in it.left until it.right && y in it.top until it.bottom })
        }
        assertTrue(iconBoxes(1280,720,-1,0).isEmpty())
    }
}

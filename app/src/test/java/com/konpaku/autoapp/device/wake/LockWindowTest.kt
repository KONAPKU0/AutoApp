package com.konpaku.autoapp.device.wake

import org.junit.Assert.*
import org.junit.Test

class LockWindowTest {
    private val normal = listOf(" mCurrentFocus=Window{abc u0 NotificationShade}",
        " Window #6 Window{abc u0 NotificationShade}:",
        "  mDisplayId=0 mSession=Session{def 100:1000}",
        "  mOwnerUid=1000 showForAllUsers=true package=com.android.systemui appop=NONE",
        "  mAttrs={(0,0) ty=NOTIFICATION_SHADE fmt=TRANSLUCENT")
    @Test fun acceptsExactSystemWindowOnMainDisplay() {
        assertTrue(LockWindow.verified(normal.asSequence(),1000))
        assertTrue(LockWindow.verified((normal.drop(1)+normal.first()).asSequence(),1000))
    }
    @Test fun inactiveSecondaryDisplayNeedsExplicitPrimaryFocus() {
        val groups = listOf("Display: mDisplayId=97 (organized)", "mCurrentFocus=null") + normal
        assertTrue(LockWindow.verified((groups+"mTopFocusedDisplayId=0").asSequence(),1000))
        assertFalse(LockWindow.verified((groups+"mTopFocusedDisplayId=97").asSequence(),1000))
        assertFalse(LockWindow.verified(groups.asSequence(),1000))
    }

    @Test fun sameSystemUidDoesNotAuthorizeOtherWindows() {
        fun deny(from:String,to:String) = assertFalse(LockWindow.verified(normal.map{it.replace(from,to)}.asSequence(),1000))
        deny("systemui","settings")
        deny("systemui","systemui.other")
        deny("mDisplayId=0","mDisplayId=1")
        deny("#6 Window{abc","#6 Window{aaa")
        deny("NOTIFICATION_SHADE","APPLICATION")
        deny("NotificationShade","Other")
        deny("u0 ","u10 ")
        assertFalse(LockWindow.verified((normal+normal.first()).asSequence(),1000))
        assertFalse(LockWindow.verified(normal.asSequence(),10001))
    }
}

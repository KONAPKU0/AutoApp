package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.PopupKind
import com.konpaku.autoapp.data.PopupRule

/** A read-only observation has no recorded button and dialog body to authenticate a prompt. */
internal inline fun Kind.guardObservation(hasApproval: () -> Boolean) {
    if (this == Kind.IF || this == Kind.WAIT_TEXT || this == Kind.WAIT_IMAGE) {
        check(!hasApproval()) { "出现了未录制的确认弹窗，请手动处理" }
    }
}

/** Called only after selectPopup has validated the live title and checked safety warnings.
 * A target visible behind an overlay never grants permission to touch it. */
internal inline fun PopupRule.belongsToScript(
    inject: Boolean,
    observed: () -> Boolean,
    recordedTitle: () -> Boolean = { false },
): Boolean = kind == PopupKind.REWARD && if (inject) recordedTitle() else observed()

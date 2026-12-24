package com.konpaku.autoapp.device.wake

/** Some OEMs put System UI and unrelated activities under the same system UID.
 * Require the exact focused window and its owner on the primary display. Keep
 * only window identifiers and safety flags. Never retain the dump or any text. */
internal object LockWindow {
    private val focus = Regex("""^mCurrentFocus=Window\{([a-fA-F0-9]+) u0 (?:NotificationShade|Keyguard|Bouncer)\}""")
    private val header = Regex("""^Window #\d+ Window\{([a-fA-F0-9]+) u0 (?:NotificationShade|Keyguard|Bouncer)\}:""")
    private val pkg = Regex("""(?:^|\s)package=com\.android\.systemui(?:\s|$)""")

    fun verified(lines:Sequence<String>,uid:Int):Boolean {
        var current:String? = null
        var topPrimary = false
        var emptyDisplay = false
        var candidate:String? = null
        var primary=false
        var owner=false
        val valid = mutableSetOf<String>()
        for (line in lines) {
            val row = line.trimStart()
            when {
                row.startsWith("mTopFocusedDisplayId=") -> {
                    if (row.trimEnd() != "mTopFocusedDisplayId=0") return false
                    topPrimary = true
                }
                row.trimEnd() == "mCurrentFocus=null" -> emptyDisplay = true
                row.startsWith("mCurrentFocus=") -> {
                    if (current != null) return false
                    current = focus.matchEntire(row.trimEnd())?.groupValues?.get(1) ?: return false
                }
                row.startsWith("Window #") -> {
                    candidate = header.find(row)?.groupValues?.get(1)
                    primary = false
                    owner = false
                }
                candidate == null -> continue
                row.startsWith("mDisplayId=") -> primary = row.startsWith("mDisplayId=0 ")
                row.startsWith("mOwnerUid=") -> owner = row.startsWith("mOwnerUid=$uid ") && pkg.containsMatchIn(row)
                row.startsWith("mAttrs=") -> {
                    if (primary && owner && (row.contains(" ty=NOTIFICATION_SHADE ") ||
                            row.contains(" ty=KEYGUARD "))) valid.add(candidate)
                    candidate = null
                }
            }
        }
        return (!emptyDisplay || topPrimary) && current != null && current in valid
    }
}

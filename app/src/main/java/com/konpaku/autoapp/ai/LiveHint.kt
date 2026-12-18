package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.matchesButton

/** A choice can only select text read at the recorded touch or a verified crop from that frame. */
internal class LiveChoice(
    val caption: String,
    val area: Region,
    val enhance: Enhancement,
    val text: String = "",
    val box: Region? = null,
    val template: ByteArray? = null,
    val fuzzy: Boolean = false,
)

internal class LiveHint(
    val index: Int,
    val detail: String,
    val choices: List<LiveChoice> = emptyList(),
    // Only low confidence or a loading screen warrants an unattended reminder.
    val needsReview: Boolean = false,
)

internal fun compactLabel(raw: String): String? {
    val source = Suggestions.gameLabel(raw)
    if (source.isEmpty() || isLoadingLabel(source) || Safety.approval(source)) return null
    val base = source.trimEnd { it.isDigit() || it.isWhitespace() || it in "()（）:/：%％" }
    if (base.length < 2 || base == source || base.none(Char::isLetter) ||
        !source.drop(base.length).any(Char::isDigit)) return null
    return base.takeIf { matchesButton(source, it, true) && !Safety.blocked(it) }
}

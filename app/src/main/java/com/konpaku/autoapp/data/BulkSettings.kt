package com.konpaku.autoapp.data

internal fun Step.bulkSettings(delay:Long?,timeout:Long?,percent:Int?,match:Boolean?): Step {
    require(percent==null || percent in 50..100)
    val picture = kind==Kind.TAP_IMAGE || kind==Kind.WAIT_IMAGE
    val word = kind==Kind.TAP_TEXT || kind==Kind.WAIT_TEXT
    return copy(delayMs=delay ?: delayMs, timeoutMs=timeout ?: timeoutMs,
        threshold=if (picture && percent!=null) percent/100f else threshold,
        fuzzy=if (word && match!=null) match else fuzzy)
}

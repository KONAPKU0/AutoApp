package com.konpaku.autoapp.engine

/** False is a positive match of the second branch. Null alone represents missing evidence. */
internal class StableObservation {
    private var last: Boolean? = null

    fun observe(value:Boolean?):Boolean {
        val ready = value!=null && value==last
        last=value
        return ready
    }
}

package com.konpaku.autoapp.engine

/** False is a positive match of the second branch. Null alone represents missing evidence. */
internal class StableObservation {
    private var last: Boolean? = null
    private var lastPage: Int? = null

    fun observe(value:Boolean?, page:Int? = null):Boolean {
        val ready = value!=null && value==last && page==lastPage
        last=value
        lastPage=page
        return ready
    }
}

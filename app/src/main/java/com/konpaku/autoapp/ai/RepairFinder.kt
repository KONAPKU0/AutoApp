package com.konpaku.autoapp.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream

private fun Label.anchor()=Anchor(Region(box.left,box.top,box.right,box.bottom), score, text)

internal fun findRepair(script: Script, record: TaskRecord, store:Store, vision:Vision, info:Diagnosis,
                        frame:Bitmap, labels:List<Label>):Repair? {
    if (!info.mayRetarget() || record.state!=TaskState.FAILED || record.failureImage=="failure.jpg" ||
        frame.width!=script.game.width || frame.height!=script.game.height) return null
    val s=script.steps[record.step-1]
    if (s!=info.step || !record.reason.startsWith(s.name+" · 等待目标超时")) return null
    if(s.kind.isTap()){
        val marker=s.resultMarker(script.steps.getOrNull(record.step)) ?: return null
        if(FrameMatcher(script,store,vision).arrived(marker,frame,labels,true)) return null
    }
    val photo=Reports.image(store,script,record)
    if(photo.isBlank()) return null
    val icon=if(s.image.isNotBlank() && s.kind in setOf(Kind.TAP_IMAGE,Kind.WAIT_IMAGE)) {
        val template=BitmapFactory.decodeFile(store.file(script,s.image).path)
        template?.let { try { vision.uniqueShape(frame,it)?.anchor() } finally { it.recycle() } }
    } else null
    val candidate=info.chooseAnchor(script.game,labels.map { it.anchor() },icon) ?: return null
    val b=candidate.box
    val crop=Bitmap.createBitmap(frame,b.left,b.top,b.right-b.left,b.bottom-b.top)
    val bytes=try {
        if(candidate.label.isEmpty() && vision.match(frame,crop,Rect(b.left,b.top,b.right,b.bottom))==null) return null
        ByteArrayOutputStream().also { check(crop.compress(Bitmap.CompressFormat.PNG,100,it)) }.toByteArray()
    } finally { crop.recycle() }
    return Repair(candidate,bytes,store.file(script,photo).readBytes().fingerprint())
}

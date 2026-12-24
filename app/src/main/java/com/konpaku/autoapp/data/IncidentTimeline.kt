package com.konpaku.autoapp.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class IncidentPhase(val title:String) {
    LOOKUP("查找目标"), LOADING("等待加载"), DOWN("发出触控"), VERIFY("核对结果")
}

@Serializable
internal data class IncidentMark(val time:Long, val step:Int, val phase:IncidentPhase, val region:Region?,
                                val x:Int?=null, val y:Int?=null)
internal data class IncidentFrame(val mark:IncidentMark,val bytes:ByteArray)

private const val LIMIT = 3*1024*1024
private const val MAX_COUNT = 12
private const val SPAN = 10_000L

/** Accept only already screened observations. Never re-read the capture feed. */
internal class IncidentTimeline {
    private val frames = ArrayDeque<IncidentFrame>()
    private var last: IncidentFrame? = null
    fun clear() { frames.clear(); last=null }

    fun observe(now:Long, step:Int, phase:IncidentPhase, region:Region?, bytes:ByteArray?) {
        if (bytes == null || bytes.size !in 1..LIMIT || step<=0) { clear(); return }
        val frame = IncidentFrame(IncidentMark(now,step,phase,region),bytes)
        last = frame
        val previous=frames.lastOrNull()?.mark
        if (previous!=null && previous.step==step && previous.phase==phase && now-previous.time < 600) return
        add(frame)
    }

    fun sent(now:Long,step:Int,x:Int,y:Int) {
        val before=last?.takeIf { it.mark.step==step && now-it.mark.time in 0..2500L } ?: return
        add(IncidentFrame(before.mark.copy(time=now,phase=IncidentPhase.DOWN,x=x,y=y),before.bytes))
        last=null
    }

    private fun add(frame:IncidentFrame) {
        frames.addLast(frame)
        while (frames.size>MAX_COUNT || frames.sumOf { it.bytes.size }>LIMIT ||
            frame.mark.time-frames.first().mark.time>SPAN) frames.removeFirst()
    }

    fun encode(now:Long):ByteArray? {
        last?.let { if(it!==frames.lastOrNull()) add(it) }
        val recent=frames.filter { now-it.mark.time in 0..SPAN }
        if (recent.isEmpty()) return null
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use { writer ->
            writer.writeInt(recent.size)
            for ((mark,bytes) in recent) {
                writer.writeUTF(Json.encodeToString(mark.copy(time=now-mark.time)))
                writer.writeInt(bytes.size)
                writer.write(bytes)
            }
        }
        return out.toByteArray()
    }
}

private const val MAX_DISK = 12L*1024*1024
internal fun Store.incidentFrames(script:Script, record:TaskRecord):List<IncidentFrame> = runCatching {
    val image=Reports.image(this,script,record)
    require(image.isNotEmpty() && image!="failure.jpg")
    val input=file(script,"incidents").resolve("$image.bin")
    require(input.length() in 1..(LIMIT+32768L))
    DataInputStream(input.inputStream().buffered()).use { data ->
        var remaining=LIMIT
        List(data.readInt().also { require(it in 1..MAX_COUNT) }) {
            val mark=Json.decodeFromString<IncidentMark>(data.readUTF())
            require(mark.time in 0..SPAN && mark.step>0)
            val size=data.readInt().also { require(it in 1..remaining) }
            remaining-=size
            IncidentFrame(mark,ByteArray(size).also { data.readFully(it) })
        }
    }
}.getOrDefault(emptyList())

internal fun Store.trimIncidents(script:Script) {
    val files=file(script,"incidents").listFiles().orEmpty()
        .filter { it.name.matches(Regex("failure-[0-9]+[.]jpg[.]bin")) }
        .sortedByDescending { it.name }
    var used=0L
    files.forEachIndexed { i,f ->
        used+=f.length()
        if (used>MAX_DISK || i>=6 || !file(script,f.name.removeSuffix(".bin")).isFile) f.delete()
    }
}

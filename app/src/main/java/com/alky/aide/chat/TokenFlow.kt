package com.alky.aide

import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject

// A new inbox belongs to one uninterrupted visit to the visible conversation.
// Producers never queue text or replay traffic from a hidden page.
internal class TokenFlow {
    @Volatile var inbox:TokenInbox?=null
    // UI thread only. Read the active list only while a burst is moving.
    var scrolling:(()->Boolean)?=null
}

internal class TokenInbox(val bitShare:Int=0) {
    class Batch(var up:Long=0,var down:Long=0)
    private val wake=Channel<Unit>(Channel.CONFLATED)
    private var input=0L
    private var output=0L

    fun add(up:Long,down:Long){
        val weight=10-bitShare
        if(weight>0)accumulate(up*weight,down*weight)
    }
    fun bytes(sent:Int,received:Int){
        if(bitShare>0)accumulate(sent*32L*bitShare,received*32L*bitShare)
    }
    @Synchronized private fun accumulate(up:Long,down:Long){
        if(up==0L && down==0L)return
        val idle=input==0L && output==0L
        input+=up
        output+=down
        if(idle)wake.trySend(Unit)
    }
    suspend fun awaitData(){wake.receive()}

    @Synchronized fun drain(batch:Batch){
        batch.up=(input+9)/10
        batch.down=(output+9)/10
        if(input!=0L || output!=0L)wake.tryReceive()
        input=0
        output=0
    }
}

// Estimate in quarter tokens to avoid rounding every short SSE fragment up.
// Bounded sampling keeps a large paste or tool receipt off the hot path.
internal fun textUnits(text:String,from:Int=0):Long {
    val length=text.length-from
    if(length<=0)return 0
    val samples=minOf(length,96)
    var units=0L
    for(i in 0 until samples){
        val ch=text[if(length==samples)from+i else from+(i.toLong()*length/samples).toInt()]
        units+=when {
            ch.code<128->1
            ch.code<0x2e80->2
            else->4
        }
    }
    return units*length/samples
}

private fun messageUnits(message:JSONObject):Long {
    val content=message.opt("content")
    var total=if(content is String)textUnits(content) else 0L
    if(content is JSONArray)for(i in 0 until content.length()){
        val text=content.optJSONObject(i)?.opt("text") as? String ?: continue
        total+=textUnits(text)
    }
    val calls=message.optJSONArray("tool_calls") ?: return total
    for(i in 0 until calls.length()){
        val fn=calls.optJSONObject(i)?.optJSONObject("function") ?: continue
        total+=textUnits(fn.opt("name") as? String ?: "")
        total+=textUnits(fn.opt("arguments") as? String ?: "")
    }
    return total
}

/** Per-turn visual estimates only. TurnMeter remains the source for saved usage. */
internal class TokenPulse(private val flow:TokenFlow) {
    private val initial=flow.inbox
    private var sent=0L
    private var received=0L

    fun bytesSent(count:Int){flow.inbox?.bytes(count,0)}
    fun bytesReceived(count:Int){flow.inbox?.bytes(0,count)}
    private fun tokenSink()=flow.inbox?.takeIf {it.bitShare<10}

    fun request(messages:JSONArray){
        val inbox=tokenSink() ?: return
        var total=0L
        for(i in 0 until messages.length()){
            total+=messageUnits(messages.optJSONObject(i) ?: continue)
        }
        emit(inbox,total,0)
    }
    fun up(text:String) { emit(tokenSink() ?: return,textUnits(text),0) }
    fun down(text:String,from:Int=0) { emit(tokenSink() ?: return,0,textUnits(text,from)) }
    fun reply(message:JSONObject) { emit(tokenSink() ?: return,0,messageUnits(message)) }

    @Synchronized private fun emit(inbox:TokenInbox,up:Long,down:Long){
        sent+=up
        received+=down
        inbox.add(up,down)
    }

    // Apply only the missing part of a cumulative report. Never replay the whole
    // prompt on completion, or backfill an interval spent on another page.
    @Synchronized fun calibrate(usage:TurnUsage){
        val inbox=tokenSink() ?: return
        if(inbox!==initial || usage.estimated)return
        val p=usage.parts
        val up=(p.input+p.cached).coerceIn(0,Long.MAX_VALUE/80)*4
        val down=(p.output+p.reasoning).coerceIn(0,Long.MAX_VALUE/80)*4
        emit(inbox,(up-sent).coerceAtLeast(0),(down-received).coerceAtLeast(0))
    }
}

// Count payload bytes at the stream boundary. No second serialization, traffic
// polling, or copies of model data. A byte is 8 bits, one visual token is 4 units.
internal fun java.io.InputStream.countReply(pulse:()->TokenPulse?)=
    object:java.io.FilterInputStream(this){
        override fun read():Int=super.read().also {if(it>=0)pulse()?.bytesReceived(1)}
        override fun read(buffer:ByteArray,off:Int,len:Int):Int=
            super.read(buffer,off,len).also {if(it>0)pulse()?.bytesReceived(it)}
    }

internal fun java.io.OutputStream.countRequest(pulse:()->TokenPulse?)=
    object:java.io.FilterOutputStream(this){
        override fun write(b:Int){
            out.write(b)
            pulse()?.bytesSent(1)
        }
        override fun write(buffer:ByteArray,off:Int,len:Int){
            out.write(buffer,off,len)
            pulse()?.bytesSent(len)
        }
    }

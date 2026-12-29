package com.alky.aide

// Heights only. Never carry TextViews, clickable spans, or a renderer bound
// to another workspace. The row identity comes from the verified transcript.
internal class ReplyFootprints {
    private class Size(val body:String,val width:Int,val density:Float,val scale:Float,val height:Int)
    private val sizes=linkedMapOf<Int,Size>()

    fun remember(offset:Int,body:String,width:Int,density:Float,scale:Float,height:Int) {
        if(offset<0 || width<=0 || height<=0 || body.length>48*1024)return
        sizes.remove(offset)
        sizes[offset]=Size(body,width,density,scale,height)
        if(sizes.size>12)sizes.remove(sizes.keys.first())
    }

    fun height(offset:Int,body:String,width:Int,density:Float,scale:Float):Int {
        val old=sizes[offset] ?: return 0
        return if(old.body===body && old.width==width && old.density==density && old.scale==scale)old.height else 0
    }

    fun snapshot()=ReplyFootprints().also {it.sizes.putAll(sizes)}
}

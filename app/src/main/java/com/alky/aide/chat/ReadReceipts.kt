package com.alky.aide

import org.json.JSONObject

/**
 * One remote turn only. Tools have already run, including authorization and
 * change detection. Compact the model's text, never the stored card or call ID.
 */
internal class ReadReceipts(private val codex:Boolean) {
    private data class Key(val tool:String,val arguments:String)
    private val recent=linkedMapOf<Key,JSONObject>()
    private var lines:Pair<String,JSONObject>?=null

    fun clear(){
        recent.clear()
        lines=null
    }

    fun record(name:String,args:JSONObject,receipt:JSONObject,ok:Boolean=true){
        if(!ok || !isReadTool(name)){
            clear()
            return
        }
        val text=receipt.optString("content")
        val key=Key(name,args.toString())
        val previous=recent.remove(key)
        val block=lines
        lines=null
        // Codex resolves each dynamic tool once. Only refer to its immediately
        // preceding full result, then reset so a further reread is always full.
        if(codex)recent.clear()
        if(text.length<128)return
        if(previous?.optString("content")==text){
            if(codex){
                receipt.put("content","[已重新读取，结果与上一次调用完全相同，共 "+text.length+" 字符]")
                return
            }
            // Native resends its history newest-first for budgeting. Keep the
            // newest full text so trimming older exchanges cannot orphan it.
            previous.put("content","[相同读取已合并，见后续同参数调用的结果]")
        }else if(name=="read_lines" && block!=null && block.first==args.optString("path")){
            val old=block.second.optString("content")
            val overlap=overlap(old,text)
            if(overlap>=128){
                if(codex){
                    receipt.put("content","[开头重叠行与上次读取一致]\n"+text.substring(overlap).removePrefix("\n"))
                    return
                }
                block.second.put("content",old.dropLast(overlap)+"[重叠行见下一次读取]")
            }
        }
        if(name=="read_lines")lines=args.optString("path") to receipt
        recent[key]=receipt
        if(recent.size>12)recent.remove(recent.keys.first())
    }

    // Match complete numbered rows only. A changed line or a partial row at
    // the output length cap must remain visible to the model.
    private fun overlap(old:String,text:String):Int {
        val number=text.substringBefore("  ","").toIntOrNull() ?: return 0
        val start=if(old.startsWith("$number  "))0 else old.indexOf("\n$number  ").let {if(it<0)return 0 else it+1}
        val length=old.length-start
        if(length>text.length || (length<text.length && text[length]!='\n'))return 0
        return if(old.regionMatches(start,text,0,length))length else 0
    }
}

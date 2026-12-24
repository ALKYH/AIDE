package com.alky.aide

data class SourceIssue(val path:String,val line:Int,val column:Int,val message:String)

fun findInText(path:String,source:String,query:String,limit:Int):List<SourceIssue> {
    if(query.isEmpty())return emptyList()
    val hits=mutableListOf<SourceIssue>()
    for((lineIndex,line) in source.lineSequence().withIndex()) {
        var start=0
        while(hits.size<limit){
            val at=line.indexOf(query,start,ignoreCase=true)
            if(at<0)break
            val preview=line.substring((at-35).coerceAtLeast(0),(at+query.length+70).coerceAtMost(line.length)).trim()
            hits+=SourceIssue(path,lineIndex+1,at+1,preview)
            start=at+query.length
        }
        if(hits.size==limit)break
    }
    return hits
}

fun replaceAt(source:String,line:Int,column:Int,before:String,after:String,ignoreCase:Boolean=false):String {
    require(line>0 && column>0 && before.isNotEmpty()){"请输入有效行列和要替换的文本"}
    var start=0
    repeat(line-1){
        val newline=source.indexOf('\n',start)
        require(newline>=0){"行号已失效，请重新查找"}
        start=newline+1
    }
    val end=source.indexOf('\n',start).let {if(it<0)source.length else it}
    require(column-1<=end-start){"列号已失效，请重新查找"}
    val at=start+column-1
    require(source.regionMatches(at,before,0,before.length,ignoreCase)){
        // Report a unique same-line match, but do not silently retarget an edit.
        val row=source.substring(start,end)
        val match=row.indexOf(before,ignoreCase=ignoreCase)
        if(match>=0 && row.lastIndexOf(before,ignoreCase=ignoreCase)==match)
            "位置不匹配，未修改。原文在第 $line 行第 ${match+1} 列唯一匹配，请核对后使用该位置。"
        else "源码已变化，请重新查找"
    }
    return source.replaceRange(at,at+before.length,after)
}

class EditHistory {
    private val undo=ArrayDeque<String>()
    private val redo=ArrayDeque<String>()
    private var head:String?=null
    fun historyChars()=undo.sumOf {it.length.toLong()}+redo.sumOf {it.length.toLong()}
    fun canUndo(text:String)=head==text && undo.isNotEmpty()
    fun canRedo(text:String)=head==text && redo.isNotEmpty()
    fun record(before:String,after:String){
        if(before==after)return
        if(before!=head)undo.clear()
        redo.clear()
        undo.addLast(before)
        var chars=undo.sumOf {it.length.toLong()}
        while(undo.size>64 || (chars>2_000_000 && undo.size>1))chars-=undo.removeFirst().length
        head=after
    }
    fun undo(text:String):String {
        if(!canUndo(text))return text
        redo.addLast(text)
        return undo.removeLast().also {head=it}
    }
    fun redo(text:String):String {
        if(!canRedo(text))return text
        undo.addLast(text)
        return redo.removeLast().also {head=it}
    }
}

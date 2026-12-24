package com.alky.aide

internal data class IndentedText(val text:String,val start:Int,val end:Int)

/** TextRange offsets are directional, with the larger endpoint exclusive. */
internal fun indentText(text:String,start:Int,end:Int,width:Int,outdent:Boolean=false):IndentedText {
    require(start in 0..text.length && end in 0..text.length && width>0)
    val spaces=if(outdent)"" else " ".repeat(width)
    if(start==end && !outdent){
        return IndentedText(text.replaceRange(start,start,spaces),start+width,start+width)
    }

    val from=minOf(start,end)
    val to=maxOf(start,end)
    val first=text.lastIndexOf('\n',from-1)+1
    var left=from
    var right=to
    val result=buildString(text.length){
        appendRange(text,0,first)
        var line=first
        do {
            val next=text.indexOf('\n',line).let {if(it<0)text.length else it+1}
            // Copy line endings verbatim. Do not add whitespace to empty lines.
            val empty=line==text.length || text[line]=='\n' || text[line]=='\r'
            var after=line
            if(outdent){
                while(after-line<width && text.getOrNull(after)==' ')after++
                if(after-line<width && text.getOrNull(after)=='\t')after++
            }else if(!empty)append(spaces)
            // A selection starting at column one continues to include its indent.
            // A caret inside deleted whitespace stops at the start of that line.
            if(line==first && from>line)left=length+(from-after).coerceAtLeast(0)
            if(to<=next)right=length+(to-after).coerceAtLeast(0)
            appendRange(text,after,next)
            line=next
        }while(line<to)
        appendRange(text,line,text.length)
    }
    return if(start<=end)IndentedText(result,left,right) else IndentedText(result,right,left)
}

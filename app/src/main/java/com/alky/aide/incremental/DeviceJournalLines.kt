package com.alky.aide

import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.eclipse.jgit.merge.MergeAlgorithm

/** Keep line separators in the merge image. This preserves CRLF and missing
 * terminal newlines rather than normalizing a user's document on undo. */
private class TextImage(value:ByteArray){
    val raw:RawText
    val rows:List<String>
    init {
        require(value.size<=2*1024*1024 && value.none {it==0.toByte()}){"逐行处理仅支持 2 MiB 以内的文本"}
        val text=value.decodeToString(throwOnInvalidSequence=true)
        raw=RawText(value)
        check(raw.size()<=100000){"行数过多，请查看文件级变更"}
        rows=buildList(raw.size()){
            var start=0
            while(start<text.length){
                val end=text.indexOf('\n',start).let {if(it<0)text.length else it+1}
                add(text.substring(start,end))
                start=end
            }
        }
        check(rows.size==raw.size()){"无法核对行号"}
    }
}

private const val overlapMessage="后续操作修改了同一段内容，已保留当前文件"

internal class DeviceJournalLines(private val store:DeviceJournalStore){
    private val diff=HistogramDiff()
    private val comparer=RawTextComparator.DEFAULT

    /** A reverse edit uses AFTER as the base, live as ours, BEFORE as theirs.
     * Base runs are indexed in the base, so re-map them after inserted lines. */
    fun reverse(change:ChangeRecord,live:ByteArray,
                accept:((previous:Boolean,index:Int)->Unit)?=null):ByteArray{
        val base=TextImage(checkNotNull(store.image(change.after)))
        val current=TextImage(live)
        val prior=TextImage(checkNotNull(store.image(change.before)))
        for(image in listOf(base,current,prior)){
            check(image.rows.toSet().size==image.rows.size){"存在重复行，无法可靠地单独撤销这次修改"}
        }
        val merge=MergeAlgorithm(diff).merge(comparer,base.raw,current.raw,prior.raw)
        check(!merge.containsConflicts()){overlapMessage}
        val currentIndex=current.rows.withIndex().associate {it.value to it.index}
        val proposal=buildString {
            for(chunk in merge){
                for(index in chunk.begin until chunk.end){
                    val old=chunk.sequenceIndex==2
                    val source=when(chunk.sequenceIndex){
                        0->checkNotNull(currentIndex[base.rows[index]]){overlapMessage}
                        1,2->index
                        else->error(overlapMessage)
                    }
                    val line=if(old)prior.rows[source] else current.rows[source]
                    check(isEmpty() || last()=='\n'){overlapMessage}
                    append(line)
                    accept?.invoke(old,source)
                }
            }
        }.toByteArray()
        check(!proposal.contentEquals(live)){overlapMessage}
        return proposal
    }

    private fun chain(start:String):List<ChangeRecord>{
        val result=mutableListOf<ChangeRecord>()
        var path=start
        var beforeId=Long.MAX_VALUE
        while(true){
            var follow=false
            for(row in store.history(path,beforeId)){
                val event=row.info
                if(event.directory || event.path!=path)break
                result+=row
                if(event.previousPath.isNotEmpty()){
                    path=event.previousPath
                    beforeId=event.id
                    follow=true
                    break
                }
                // A newly created file starts a fresh identity. Undoing a
                // deletion, however, restores that file and its line owners.
                if(event.kind=="A" && event.inverse==null)break
            }
            if(!follow)break
        }
        return result.asReversed()
    }

    fun blame(path:String,current:ByteArray?):List<DeviceLine>{
        if(current==null)return emptyList()
        val history=chain(path)
        val inverses=history.mapNotNull {it.info.inverse}.toSet()
        val originals=mutableMapOf<Long,Pair<ChangeRecord,List<DeviceChange?>>>()
        var source=TextImage(byteArrayOf())
        var owners=listOf<DeviceChange?>()
        fun step(next:ByteArray?,writer:DeviceChange?,restored:List<DeviceChange?>?=null){
            val after=TextImage(next ?: byteArrayOf())
            owners=if(restored!=null)restored else buildList(after.rows.size){
                var pos=0
                for(edit in diff.diff(comparer,source.raw,after.raw)){
                    addAll(owners.subList(pos,edit.beginA))
                    repeat(edit.lengthB){add(writer)}
                    pos=edit.endA
                }
                addAll(owners.subList(pos,owners.size))
            }
            check(owners.size==after.rows.size){"无法匹配当前版本的行号"}
            source=after
        }
        var last:String?=null
        for(record in history){
            val event=record.info
            // Do not credit external changes to the next person to press Save.
            if(record.before!=last)step(store.image(record.before),null)
            if(event.id in inverses)originals[event.id]=record to owners
            if(record.before!=record.after){
                val original=event.inverse?.let(originals::remove)
                val restored=original?.let {(prior,old)->
                    if(record.before==prior.after)old else buildList {
                        val proposal=reverse(prior,checkNotNull(store.image(record.before))){previous,index->
                            add(if(previous)old[index] else owners[index])
                        }
                        check(proposal.contentEquals(store.image(record.after))){"历史版本与行号不匹配"}
                    }
                }
                step(store.image(record.after),event.takeIf {it.inverse==null},restored)
            }
            last=record.after
        }
        step(current,null)
        return source.rows.mapIndexed {index,line->
            DeviceLine(index+1,line.removeSuffix("\n").removeSuffix("\r"),owners[index])
        }
    }
}

package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

/** Workspace-local, independent of the transcript and undo history. I/O thread only. */
internal class MonitoredFiles(private val journal:DeviceJournal){
    private val files=journal.files
    private val store=DeviceJournalStore(files.ws)
    private val prefs=files.ws.preferences
    private val key="device.monitored.v1"

    // A positive ID identifies the change that first introduced the file. Zero
    // is an explicit selection, which must survive undoing an assistant edit.
    private inner class State(raw:String?){
        var cursor=0L
        val members=linkedMapOf<String,Long>()
        val waiting=linkedSetOf<Long>()
        // Remember the original membership by deletion ID, never by a stale name.
        // Only the journal's verified inverse may restore it.
        val deletions=mutableMapOf<Long,Long>()

        init {
            if(raw!=null){
                val data=JSONObject(raw)
                cursor=data.getLong("cursor")
                val paths=data.getJSONArray("files")
                for(i in 0 until paths.length()){
                    val pair=paths.getJSONArray(i)
                    members[pair.getString(0)]=pair.getLong(1)
                }
                data.optJSONArray("deletions")?.let {deleted->
                    for(i in 0 until deleted.length()){
                        val pair=deleted.getJSONArray(i)
                        deletions[pair.getLong(0)]=pair.getLong(1)
                    }
                }
                val pending=data.getJSONArray("waiting")
                for(i in 0 until pending.length())waiting.add(pending.getLong(i))
            }
        }

        fun encode():String{
            val paths=JSONArray()
            members.forEach { (path,id)->paths.put(JSONArray().put(path).put(id)) }
            val deleted=JSONArray()
            deletions.forEach {(id,source)->deleted.put(JSONArray().put(id).put(source))}
            return JSONObject().put("cursor",cursor).put("files",paths).put("waiting",JSONArray(waiting))
                .put("deletions",deleted).toString()
        }

        fun merge(event:DeviceChange,removed:String?){
            when(event.state){
                "pending","recovered","unavailable"->{
                    // Recovery can be confirmed after later, unrelated IDs were consumed.
                    if(event.path!=removed && event.previousPath!=removed)waiting.add(event.id)
                    else waiting.remove(event.id)
                    return
                }
                else->waiting.remove(event.id)
            }
            if(event.state!="applied")return
            val path=event.path
            if(event.directory || event.kind=="D"){
                val source=members.remove(path)
                if(source!=null && event.inverse==null && !event.directory)deletions[event.id]=source
                return
            }
            if(event.kind=="A" && event.inverse!=null){
                deletions.remove(event.inverse)?.let {members[path]=it}
                return
            }
            val moved=if(event.kind=="R")members.remove(event.previousPath) else null
            if(path.startsWith("home/") || '/' !in path)return
            val source=moved ?: members[path]
            if(event.inverse!=null && event.inverse==source){
                // A non-overlapping later edit may have survived this undo.
                val remaining=store.query("""id>? AND id<? AND path=? AND directory=0
                    AND state='applied' AND inverse IS NULL AND turn!='' AND thread!=''
                    AND NOT EXISTS(SELECT 1 FROM events u WHERE u.inverse=e.id AND u.state='applied')
                    ORDER BY id LIMIT 1""",source.toString(),event.id.toString(),path).firstOrNull()
                if(remaining==null)members.remove(path) else members[path]=remaining.info.id
                return
            }
            val author=event.author
            val assistant=event.inverse==null && !event.undone && author.turn.isNotBlank() && author.thread.isNotBlank()
            if(moved!=null || assistant){
                members.remove(path)
                members[path]=source ?: event.id
            }
        }
    }

    private fun persist(state:State){
        check(prefs.edit().putString(key,state.encode()).commit()){"无法保存监控文件列表"}
    }

    // Use the journal's writer gate, including across different instances. Commit
    // membership and watermark together so a removal cannot replay older writes.
    private fun update(removed:String?=null,edit:(State.()->Unit)?=null):List<String> = store.exclusive {
        val state=State(prefs.getString(key,null))
        val before=state.cursor
        val waiting=state.waiting.toList()
        for(batch in waiting.chunked(256)){
            val ids=batch.joinToString(","){"?"}
            val rows=store.query("id IN ($ids) ORDER BY id",*batch.map {it.toString()}.toTypedArray())
            state.waiting.removeAll(batch.toSet())
            rows.forEach {state.merge(it.info,removed)}
        }
        do {
            val rows=store.query("id>? ORDER BY id LIMIT 256",state.cursor.toString())
            for(row in rows){
                state.merge(row.info,removed)
                state.cursor=row.info.id
            }
        }while(rows.size==256)
        edit?.invoke(state)
        if(edit!=null || state.cursor!=before || state.waiting.size!=waiting.size)persist(state)
        if(edit==null)state.members.keys.toList().asReversed() else emptyList()
    }

    private fun visible(path:String)='/' in path && !path.startsWith("home/") && files.valid(path)
    private fun head()=store.query("1 ORDER BY id DESC LIMIT 1").firstOrNull()?.info?.id ?: 0L

    // An offline volume or lost grant must not redirect a stored path to another root.
    fun paths():List<String> = update().filter(::visible)

    fun add(paths:Collection<String>){
        // Validate selected entries using metadata only. Group SAF queries by parent
        // and keep potentially slow provider calls outside the publication lock.
        val candidates=paths.filterTo(linkedSetOf(),::visible)
        require(candidates.isNotEmpty() && candidates.size==paths.distinct().size){"文件位置已失效，请重新选择"}
        val before=store.exclusive {head()}
        val documents=candidates.filter {it.startsWith("tree-")}.map {it.substringBeforeLast('/')}.distinct()
            .flatMap {parent->files.list(parent).filter {it.path in candidates && !it.directory && it.available}.map {it.path}}.toHashSet()
        val accepted=candidates.filterTo(linkedSetOf()){path->
            if(path.startsWith("tree-"))path in documents else files.local(path)?.isFile==true
        }
        check(accepted.size==candidates.size){"所选文件已移动或无法访问，请重新选择"}
        update {
            // A concurrent rename or deletion during the provider query must not
            // bring the old name back after merging the journal.
            val changed=store.query("id>? AND state='applied' AND kind IN ('D','R')",before.toString())
            check(changed.none {it.info.path in accepted || it.info.previousPath in accepted}){
                "所选文件已移动或删除，请重新选择"
            }
            for(path in accepted){
                members.remove(path)
                members[path]=0L
            }
        }
    }

    fun remove(path:String){
        update(removed=path){members.remove(path)}
    }

    fun clear(){
        store.exclusive {
            val state=State(null)
            state.cursor=head()
            persist(state)
        }
    }
}

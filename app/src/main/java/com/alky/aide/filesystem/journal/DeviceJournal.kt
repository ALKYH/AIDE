package com.alky.aide

private const val staleDeviceFile="文件已被其他操作修改，请重新读取后再试"

/**
 * Single write gateway for the device project. Call on an I/O dispatcher.
 * The database commit that prepares recovery data precedes publishing the
 * file. Only a verified publish is counted in conversation summaries.
 */
internal class DeviceJournal(val files:DeviceFiles){
    private val store=DeviceJournalStore(files.ws)

    fun recent(limit:Int=300):List<DeviceChange> =
        store.query("state NOT IN ('aborted','pending') ORDER BY id DESC LIMIT ?",
            limit.coerceIn(1,5000).toString()).map {it.info}

    /** Fold verified operations, including inverse writes, without opening a
     * single snapshot or device file. Retain the actual last event ID for diff. */
    fun net():List<DeviceChange>{
        data class Head(val origin:String,val baseline:String?,val start:Long,val latest:ChangeRecord,val current:String?)
        val heads=mutableMapOf<String,Head>()
        for(row in store.query("state='applied' ORDER BY id")){
            val event=row.info
            val from=event.previousPath.ifEmpty {event.path}
            val old=if(event.directory && event.kind=="D")"directory" else row.before
            val current=if(event.directory && event.kind=="A")"directory" else row.after
            val head=heads.remove(from)
            // A different pre-image is an external edit. Never report those
            // intervening bytes as if this project had written them.
            val next=if(head!=null && head.current==old)head.copy(latest=row,current=current)
                else Head(from,old,event.id,row,current)
            heads[event.path]=next
        }
        return heads.values.mapNotNull {head->
            val event=head.latest.info
            val kind=when{
                head.current==null && head.baseline==null->return@mapNotNull null
                head.baseline==null->"A"
                head.current==null->"D"
                head.origin!=event.path->"R"
                head.current==head.baseline->return@mapNotNull null
                else->"M"
            }
            event.copy(kind=kind,previousPath=if(kind=="R")head.origin else "",baselineEvent=head.start)
        }.sortedByDescending {it.id}
    }

    /** Verified writes in one assistant turn, independent of the history
     * window. Keep original events after undo, never attribute the inverse. */
    fun agentEvents(thread:String,turn:String?=null):List<DeviceChange>{
        if(thread.isBlank() || turn?.isBlank()==true)return emptyList()
        val eligible="thread=? AND turn!='' AND state='applied' AND inverse IS NULL"
        val selected=turn ?: store.query("$eligible ORDER BY id DESC LIMIT 1",thread)
            .firstOrNull()?.info?.author?.turn ?: return emptyList()
        return store.query("$eligible AND turn=? ORDER BY id DESC",thread,selected).map {it.info}
    }

    private fun byTurn(thread:String,turn:String):List<ChangeRecord>{
        require(thread.isNotBlank() && turn.isNotBlank()){"未选择对话轮次"}
        return store.query("thread=? AND turn=? AND state='applied' AND inverse IS NULL ORDER BY id DESC",
            thread,turn).filterNot {it.info.undone}
    }

    fun turn(thread:String,turn:String)=byTurn(thread,turn).map {it.info}
    fun images(id:Long,baseline:Long?=null):Pair<ByteArray?,ByteArray?>{
        val row=store.record(id)
        val first=if(baseline!=null && baseline!=id)store.record(baseline) else row
        return store.image(first.before) to store.image(row.after)
    }

    // A later call in the same turn may have re-read a file another writer
    // changed. Compare each uninterrupted segment separately, never blend in
    // the unrelated writer's delta. Fold metadata before loading any bodies.
    fun turnSegments(thread:String,turn:String):Map<String,List<LongRange>> =
        byTurn(thread,turn).asReversed().groupBy {it.info.path}.mapValues {(_,rows)->
            buildList {
                var first=rows.first()
                var last=first
                fun finish(){
                    if(first.before!=last.after)add(first.info.id..last.info.id)
                }
                for(i in 1 until rows.size){
                    val row=rows[i]
                    if(row.before!=last.after){finish();first=row}
                    last=row
                }
                finish()
            }
        }


    fun blame(path:String)=DeviceJournalLines(store).blame(path,files.read(path))

    private fun directoryExists(path:String):Boolean{
        require('/' in path && files.valid(path)){"请选择有效的子目录"}
        val item=files.list(path.substringBeforeLast('/')).firstOrNull {it.path==path} ?: return false
        check(item.available && item.directory){"目标位置已被占用或无法访问"}
        return true
    }

    private fun stage(path:String,author:DeviceAuthor,kind:String,from:String="",directory:Boolean=false,inverse:Long?=null)=
        DeviceChange(0,path,author,kind,System.currentTimeMillis(),previousPath=from,inverse=inverse,directory=directory)

    private fun classify(row:ChangeRecord):String{
        val event=row.info
        return try {
            if(event.directory){
                if(directoryExists(event.path)==(event.kind=="A"))"recovered" else "aborted"
            }else{
                val src=event.previousPath
                val atTarget=files.read(event.path)
                if(src.isNotEmpty()){
                    val atSource=files.read(src)
                    when {
                        atTarget==null && atSource.contentEquals(store.image(row.before))->"aborted"
                        atSource==null && atTarget.contentEquals(store.image(row.after))->"recovered"
                        else->"conflict"
                    }
                }else when {
                    atTarget.contentEquals(store.image(row.before))->"aborted"
                    atTarget.contentEquals(store.image(row.after))->"recovered"
                    else->"conflict"
                }
            }
        }catch(_:Exception){"unavailable"}
    }

    private fun paths(event:DeviceChange)=listOf(event.path,event.previousPath).filter {it.isNotEmpty()}

    private fun superseded(event:DeviceChange):String? {
        for(path in paths(event)){
            if(store.otherWriter(path,event.id))return "conflict"
            if(store.later(path,event.id).isNotEmpty())return "superseded"
        }
        return null
    }

    /** A matching post-image after interruption does not prove who wrote it. */
    fun recover()=store.exclusive {
        for(row in store.query("state IN ('pending','unavailable','recovered') ORDER BY id")){
            val state=if(superseded(row.info)!=null)"conflict" else classify(row)
            if(state!=row.info.state)store.mark(row.info.id,state)
        }
    }

    fun confirmRecovery(id:Long)=store.exclusive {
        val row=store.record(id)
        check(row.info.state=="recovered" && superseded(row.info)==null && classify(row)=="recovered"){
            "内容已变化，无法确认此前的操作"
        }
        store.mark(id,"applied")
    }

    fun status(change:DeviceChange):String{
        val row=store.record(change.id)
        if(row.info.state!="applied")return row.info.state
        return superseded(row.info) ?: when(classify(row)){
            "recovered"->"applied"
            "unavailable"->"unavailable"
            else->"conflict"
        }
    }

    /** Keep permission loss separate from actual absence. Never retry an
     * interrupted mutation on startup or blindly remove a partial move. */
    private fun publish(event:DeviceChange,old:ByteArray?,next:ByteArray?,write:()->Unit):Long{
        val id=store.prepare(event,old,next)
        try {
            write()
            val verified=when{
                event.directory->directoryExists(event.path)==(event.kind=="A")
                else->(event.previousPath.isEmpty() || files.read(event.previousPath)==null) &&
                    files.read(event.path).contentEquals(next)
            }
            check(verified){"操作后校验失败，请刷新检查当前文件"}
            store.mark(id,"applied")
        }catch(failure:Exception){
            // Leave a durable pending entry if even this update cannot be
            // committed (low space, detached volume, process termination).
            runCatching {store.mark(id,classify(store.record(id)))}
            throw failure
        }
        return id
    }

    private fun change(path:String,expected:ByteArray?,next:ByteArray?,author:DeviceAuthor,inverse:Long?=null):Long{
        require('/' in path && files.valid(path)){"无效的文件位置"}
        if(inverse==null && author.call.isNotBlank() && author.turn.isNotBlank()){
            val previous=store.query("thread=? AND turn=? AND call=? AND path=? AND state='applied' LIMIT 1",
                author.thread,author.turn,author.call,path).firstOrNull()
            if(previous!=null){
                check(!previous.info.undone && next.contentEquals(store.image(previous.after)) &&
                    expected.contentEquals(store.image(previous.before)) && next.contentEquals(files.read(path))){
                    "请求已处理，当前文件或请求内容不同"
                }
                return previous.info.id
            }
        }
        check(files.read(path).contentEquals(expected)){staleDeviceFile}
        if(expected.contentEquals(next))return 0L
        val kind=if(expected==null)"A" else if(next==null)"D" else "M"
        return publish(stage(path,author,kind,inverse=inverse),expected,next){
            files.replace(path,expected,next)
        }
    }

    fun save(path:String,expected:ByteArray?,next:ByteArray?,author:DeviceAuthor=DeviceAuthor()):Long=
        store.exclusive {change(path,expected?.copyOf(),next?.copyOf(),author)}

    private fun transfer(from:String,to:String,expected:ByteArray,author:DeviceAuthor,inverse:Long?=null):Long{
        check(files.read(from).contentEquals(expected)){staleDeviceFile}
        if(from==to)return 0
        check(files.read(to)==null){"目标位置已有同名文件"}
        return publish(stage(to,author,"R",from,inverse=inverse),expected,expected){
            files.replace(to,null,expected)
            check(files.read(to).contentEquals(expected)){"复制未能验证，已保留原文件"}
            try {
                files.replace(from,expected,null)
            }catch(e:Exception){
                throw IllegalStateException("已复制到 $to，但原位置未确认删除。请刷新核对两处文件。",e)
            }
        }
    }

    fun move(from:String,to:String,expected:ByteArray,author:DeviceAuthor=DeviceAuthor()):Long=
        store.exclusive {transfer(from,to,expected.copyOf(),author)}

    private fun directory(path:String,create:Boolean,author:DeviceAuthor,inverse:Long?=null):Long{
        check(directoryExists(path)!=create){"目录状态已变化，请刷新后重试"}
        if(!create)check(files.list(path).isEmpty()){"只能删除空目录"}
        return publish(stage(path,author,if(create)"A" else "D",directory=true,inverse=inverse),null,null){
            if(create)files.mkdir(path) else files.rmdir(path)
        }
    }
    fun mkdir(path:String,author:DeviceAuthor=DeviceAuthor(tool="新建文件夹"))=store.exclusive {directory(path,true,author)}
    fun rmdir(path:String,author:DeviceAuthor=DeviceAuthor(tool="删除空目录"))=store.exclusive {directory(path,false,author)}

    private fun eligible(row:ChangeRecord){
        val info=row.info
        check(info.state=="applied" && !info.undone && info.inverse==null){"只能撤销尚未撤销的已确认修改"}
        check(paths(info).none {store.otherWriter(it,info.id)}){"其他项目已修改该位置，已保留当前文件"}
    }

    /** Reject known overlaps, including ABA edits, even if the final bytes
     * happen to match. No inter-project membership or snapshots are exposed. */
    private fun reverse(row:ChangeRecord,after:List<ChangeRecord>,live:ByteArray?):ByteArray?{
        if(after.isEmpty()){
            check(store.image(row.after).contentEquals(live)){staleDeviceFile}
            return store.image(row.before)
        }
        check(row.info.kind=="M" && !row.info.directory){"该位置已有后续操作，无法安全撤销"}
        val lines=DeviceJournalLines(store)
        var last=row.after
        var restored:ByteArray?=null
        for(next in after){
            check(next.info.kind=="M" && next.before==last && next.info.state=="applied"){
                "后续变更不连续，请先核对文件"
            }
            last=next.after
            restored=lines.reverse(row,checkNotNull(store.image(last)))
        }
        check(store.image(last).contentEquals(live)){staleDeviceFile}
        return checkNotNull(restored)
    }

    // Run an entire preflight before touching the first file. Retain only
    // simulated versions that are needed again in this turn. The second pass
    // repeats each check at publication; cross-provider operations may still be
    // interrupted. Their individual inverse records make retries resumable.
    private fun reverseAll(rows:List<ChangeRecord>,apply:Boolean){
        val ids=rows.map {it.info.id}.toSet()
        val remaining=rows.flatMap {paths(it.info)}.groupingBy {it}.eachCount().toMutableMap()
        val versions=mutableMapOf<String,ByteArray?>()
        // During preflight the children still exist on disk. Track whether a
        // preceding inverse would remove or restore each one, including moves
        // and nested directories. Never grant removal of any other child.
        val plannedDirs=mutableMapOf<String,Boolean>()
        val plannedChildren=mutableMapOf<String,MutableMap<String,Boolean>>()
        fun touch(path:String,present:Boolean){
            if(!apply)plannedChildren.getOrPut(path.substringBeforeLast('/')){mutableMapOf()}[path]=present
        }
        fun latest(path:String)=if(path in versions)versions[path] else files.read(path)
        fun simulate(path:String,next:ByteArray?){
            touch(path,next!=null)
            val count=remaining.getValue(path)-1
            remaining[path]=count
            if(count>0)versions[path]=next else versions.remove(path)
        }
        for(row in rows){
            eligible(row)
            val event=row.info
            val path=event.path
            val writer=DeviceAuthor(tool="撤销")
            val after=paths(event).flatMap {store.later(it,event.id)}.filterNot {item->
                val next=item.info
                next.id in ids || (next.state=="applied" && (next.undone || next.inverse?.let {it>event.id}==true))
            }
            when {
                event.directory->{
                    check(after.isEmpty()){"文件夹有后续操作"}
                    val create=event.kind=="D"
                    if(apply)directory(path,create,writer,event.id)
                    else {
                        val parent=path.substringBeforeLast('/')
                        check(plannedDirs[parent]!=false){"父目录已发生变化"}
                        val exists=plannedDirs[path] ?: (plannedDirs[parent]!=true && directoryExists(path))
                        check(exists!=create){"文件夹已发生变化"}
                        val children=plannedChildren.remove(path).orEmpty()
                        if(!create){
                            check(children.values.none {it}){"文件夹已有内容，不能撤销创建"}
                            files.checkRemoval(path,children.keys,fresh=plannedDirs[path]==true)
                        }
                        plannedDirs[path]=create
                        touch(path,create)
                    }
                }
                event.kind=="R"->{
                    val source=event.previousPath
                    val current=latest(path)
                    check(after.isEmpty() && latest(source)==null && current.contentEquals(store.image(row.after))){
                        "移动后的位置或内容已发生变化"
                    }
                    if(apply)transfer(path,source,checkNotNull(current),writer,event.id)
                    simulate(path,null)
                    simulate(source,current)
                }
                else->{
                    val current=latest(path)
                    val proposal=reverse(row,after,current)
                    if(apply)change(path,current,proposal,writer,event.id)
                    simulate(path,proposal)
                }
            }
        }
    }

    private fun reverseChecked(rows:List<ChangeRecord>){
        reverseAll(rows,false)
        reverseAll(rows,true)
    }

    fun undo(id:Long)=store.exclusive {reverseChecked(listOf(store.record(id)))}
    fun undoGroup(thread:String,turns:List<String>,call:String="")=store.exclusive {
        val rows=turns.distinct().flatMap {byTurn(thread,it)}
            .filter {call.isBlank() || it.info.author.call==call}.sortedByDescending {it.info.id}
        reverseChecked(rows)
        rows.size
    }
    fun undoTurn(thread:String,turn:String)=store.exclusive {
        val rows=byTurn(thread,turn)
        try {
            reverseChecked(rows)
        }catch(failure:Exception){
            val completed=rows.size-byTurn(thread,turn).size
            if(completed>0)throw IllegalStateException(
                "已撤销 $completed / "+rows.size+" 次操作。再次撤销只会处理剩余操作。\n"+failure.message,failure)
            throw failure
        }
        rows.map {it.info.path}.distinct().size
    }

    /** Explicitly clears only this project's private records, never user files. */
    fun clearHistory(expectedHead:Long?=null)=store.exclusive {
        check(expectedHead==null || recent(1).firstOrNull()?.id==expectedHead){"历史已变化，请先刷新"}
        store.clear()
    }
}

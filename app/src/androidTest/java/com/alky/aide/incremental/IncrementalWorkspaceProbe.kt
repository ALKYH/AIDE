package com.alky.aide

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.eclipse.jgit.diff.HistogramDiff
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Feasibility harness, not a production filesystem API. Only test-created roots
 * are reachable. Small UTF-8 images live in SQLite to make recovery reproducible.
 * There is deliberately no recursive listing in the journal. */
internal class ProbeJournal(private val dir:File,private val roots:Map<String,File>):Closeable {
    data class Owner(val project:String,val thread:String,val turn:Int,val call:String)
    data class Change(val id:Long,val owner:Owner,val path:String,val before:String?,val after:String?,val inverse:Long?)
    private val db=SQLiteDatabase.openOrCreateDatabase(File(dir,"events.db"),null)
    private val reads=mutableSetOf<String>()
    val targetsRead get()=reads.toSet()
    init {
        check(db.enableWriteAheadLogging())
        db.execSQL("""CREATE TABLE IF NOT EXISTS event(
            id INTEGER PRIMARY KEY, project TEXT, thread TEXT, turn INTEGER, tool TEXT, path TEXT,
            old TEXT, new TEXT, inverse INTEGER, state TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS by_path ON event(path,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS by_project ON event(project,thread,turn,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS recent ON event(project,state,id,path,thread,turn,tool)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS pending ON event(path) WHERE state='pending'")
    }
    override fun close()=db.close()

    // A locator references one of the fixture's folders. Never accept a device path.
    private fun file(path:String):File {
        val parts=path.split('/')
        require(parts.size==2 && parts.last().matches(Regex("[a-zA-Z0-9_-]+\\.[a-zA-Z0-9]+")))
        val parent=requireNotNull(roots[parts.first()]).canonicalFile
        val f=File(parent,parts.last())
        require(f==f.canonicalFile && !Files.isSymbolicLink(f.toPath()))
        return f
    }
    fun read(path:String):String? {
        val f=file(path)
        reads.add(path)
        if(Files.notExists(f.toPath(),NOFOLLOW_LINKS))return null
        require(Files.isRegularFile(f.toPath(),NOFOLLOW_LINKS) && f.length()<=65536)
        return f.readBytes().decodeToString(throwOnInvalidSequence=true)
    }
    private fun image(path:String,value:String?){
        val target=file(path)
        if(value==null){Files.delete(target.toPath());return}
        val stage=File.createTempFile(".aide-",".tmp",target.parentFile)
        try {
            stage.outputStream().use {out->out.write(value.toByteArray());out.fd.sync()}
            Files.move(stage.toPath(),target.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        }finally {stage.delete()}
    }
    fun state(id:Long)=db.rawQuery("SELECT state FROM event WHERE id=?",arrayOf(id.toString())).use {
        check(it.moveToFirst())
        it.getString(0)
    }
    private fun mark(id:Long,state:String)=db.execSQL("UPDATE event SET state=? WHERE id=? AND state='pending'",arrayOf<Any>(state,id))

    enum class Interrupt { None, BeforeWrite, AfterWrite }

    @Synchronized fun save(who:Owner,path:String,expected:String?,next:String?,
        cut:Interrupt=Interrupt.None,inverse:Long?=null):Long {
        require(next==null || next.toByteArray().size<=65536)
        check(read(path)==expected){"stale input"}
        if(expected==next)return 0L
        val row=android.content.ContentValues().apply {
            put("project",who.project);put("thread",who.thread);put("turn",who.turn);put("tool",who.call)
            put("path",path);put("old",expected);put("new",next);put("inverse",inverse);put("state","pending")
        }
        val id=db.insertOrThrow("event",null,row)
        if(cut==Interrupt.BeforeWrite)return id
        if(read(path)!=expected){mark(id,"conflict");error("changed during preparation")}
        image(path,next)
        if(cut==Interrupt.AfterWrite)return id
        if(read(path)!=next){mark(id,"conflict");error("failed verification")}
        mark(id,"applied")
        return id
    }
    @Synchronized fun recover(){
        val pending=query("state='pending'")
        for(e in pending){
            val live=read(e.path)
            mark(e.id,when(live){e.before->"aborted";e.after->"recovered";else->"conflict"})
        }
    }
    private fun query(where:String,vararg args:String):List<Change> = db.rawQuery(
        "SELECT id,project,thread,turn,tool,path,old,new,inverse FROM event WHERE $where ORDER BY id",args
    ).use {cursor->buildList {
        while(cursor.moveToNext())add(Change(cursor.getLong(0),
            Owner(cursor.getString(1),cursor.getString(2),cursor.getInt(3),cursor.getString(4)),
            cursor.getString(5),cursor.getString(6),cursor.getString(7),if(cursor.isNull(8))null else cursor.getLong(8)))
    }}
    fun changes(project:String)=query("state='applied' AND project=?",project)
    data class Entry(val id:Long,val thread:String,val turn:Int,val tool:String,val path:String)
    fun recent(project:String,limit:Int=40)=db.rawQuery(
        """SELECT id,thread,turn,tool,path FROM event WHERE project=? AND state='applied'
           ORDER BY id DESC LIMIT ?""",arrayOf(project,limit.coerceIn(1,100).toString())
    ).use {c->buildList {
        while(c.moveToNext())add(Entry(c.getLong(0),c.getString(1),c.getInt(2),c.getString(3),c.getString(4)))
    }}
    private fun events(path:String)=query("state='applied' AND path=?",path)
    @Synchronized fun undo(change:Change,who:Owner):Long {
        check(who.project==change.owner.project && events(change.path).last()==change){"newer edit"}
        return save(who,change.path,change.after,change.before,inverse=change.id)
    }

    // Proof only for unambiguous LF text and an uninterrupted chain of saves.
    // Preview each intervening version too, so editing a line and changing it
    // back later cannot silently make a known overlap safe.
    private fun reverse(change:Change,live:String):List<Pair<Boolean,Int>> {
        val texts=listOf(checkNotNull(change.after),live,checkNotNull(change.before))
        val raw=texts.map {value->
            check(value.endsWith("\n") && '\r' !in value && '\u0000' !in value)
            val lines=value.dropLast(1).split('\n')
            check(lines.distinct().size==lines.size)
            RawText(value.toByteArray())
        }
        val merge=org.eclipse.jgit.merge.MergeAlgorithm(HistogramDiff())
            .merge(RawTextComparator.DEFAULT,raw[0],raw[1],raw[2])
        check(!merge.containsConflicts()){"overlapping edit"}
        // Common runs are indexed in the base. Resolve these into the live
        // image as later insertions can shift their row numbers.
        val liveIndex=live.dropLast(1).split('\n').withIndex().associate {it.value to it.index}
        return buildList {
            for(chunk in merge){
                for(i in chunk.begin until chunk.end)when(chunk.sequenceIndex){
                    0->add(false to liveIndex.getValue(raw[0].getString(i)))
                    1->add(false to i)
                    2->add(true to i)
                    else->error("unrecognized source")
                }
            }
        }
    }
    @Synchronized fun undoEarlier(change:Change,who:Owner):Long {
        val history=events(change.path)
        val index=history.indexOf(change)
        check(who.project==change.owner.project && index>=0 && index<history.lastIndex)
        var latest=checkNotNull(change.after)
        var proposed=""
        for(e in history.drop(index+1)){
            check(e.owner.project==who.project && e.before==latest && e.inverse==null)
            latest=checkNotNull(e.after)
            val parts=reverse(change,latest)
            val previous=checkNotNull(change.before).lines()
            val current=latest.lines()
            proposed=buildString {
                for((restored,i) in parts)appendLine(if(restored)previous[i] else current[i])
            }
            check(proposed!=latest)
        }
        return save(who,change.path,latest,proposed,inverse=change.id)
    }

    // Replay just this file on demand, preserving attribution across line shifts.
    // Unknown edits between confirmed images (or on disk) get no AI owner.
    fun blame(path:String):List<String>{
        var last:String?=null
        var text=RawText(ByteArray(0))
        var owners=listOf<String>()
        val history=events(path)
        val needed=history.mapNotNull {it.inverse}.toSet()
        val saved=mutableMapOf<Long,List<String>>()
        fun step(next:String?,author:String){
            if(last==next)return
            last=next
            val after=RawText(next.orEmpty().toByteArray())
            val edits=HistogramDiff().diff(RawTextComparator.DEFAULT,text,after)
            val lines=ArrayList<String>(after.size())
            var pos=0
            for(edit in edits){
                lines.addAll(owners.subList(pos,edit.beginA))
                repeat(edit.lengthB){lines.add(author)}
                pos=edit.endA
            }
            lines.addAll(owners.subList(pos,owners.size))
            check(lines.size==after.size())
            owners=lines
            text=after
        }
        for((index,e) in history.withIndex()){
            step(e.before,if(index==0)"原有" else "外部")
            if(e.id in needed)saved[e.id]=owners
            val restored=e.inverse?.let {id->
                val old=saved.getValue(id)
                val original=history.first {it.id==id}
                if(e.before==original.after)old else reverse(original,checkNotNull(e.before)).map {(prior,i)->
                    if(prior)old[i] else owners[i]
                }
            }
            step(e.after,e.owner.call)
            if(restored!=null){
                check(restored.size==owners.size)
                owners=restored
            }
        }
        step(read(path),if(history.isEmpty())"原有" else "外部")
        return owners
    }
}

internal class ProbeSpace(private val ctx:Context,private val publicDirs:Boolean=false):Closeable {
    private val dir=Files.createTempDirectory(ctx.noBackupFilesDir.toPath(),"ws-probe-").toFile()
    private fun external(kind:String)=if(publicDirs)Environment.getExternalStoragePublicDirectory(kind)
        else requireNotNull(ctx.getExternalFilesDir(kind))
    private val a=Files.createTempDirectory(external(Environment.DIRECTORY_DOCUMENTS).toPath(),"aide-probe-").toFile()
    private val b=Files.createTempDirectory(external(Environment.DIRECTORY_DOWNLOADS).toPath(),"aide-probe-").toFile()
    val roots=mapOf("Documents" to a,"Download" to b,"Private" to File(dir,"example").also {check(it.mkdir())})
    fun open()=ProbeJournal(dir,roots)
    override fun close(){
        for(f in listOf(a,b,dir))check(f.deleteRecursively())
    }
}

class IncrementalWorkspaceProbe {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val first=ProbeJournal.Owner("coffee","fix",1,"AI-1")
    private val second=ProbeJournal.Owner("coffee","theme",2,"AI-2")
    private val manual=ProbeJournal.Owner("coffee","",0,"手动")
    private val doc="Documents/Main.kt"
    private val other="Download/Main.kt"
    private val base="A\nB\nC\n"
    private val patch="A\nX\nC\n"

    @Test fun twoConversationsAndExternalChanges(){
        ProbeSpace(context).use {space->
            val original=File(space.roots.getValue("Documents"),"Main.kt")
            original.writeText(base)
            space.open().use {journal->
                journal.read(doc)
                assertTrue(journal.changes("coffee").isEmpty())
                assertEquals(0L,journal.save(first,doc,base,base))
                journal.save(first,doc,base,patch)
                journal.save(first,other,null,"unrelated")
                journal.save(second,doc,patch,"I\n"+patch)
                journal.save(manual,doc,"I\n"+patch,"I\nA\nX\nK\n")
                assertEquals(listOf("AI-2","原有","AI-1","手动"),journal.blame(doc))
            }
            space.open().use {journal->
                val before="I\nQ\nX\nK\n"
                original.writeText(before)
                assertEquals(listOf("AI-2","外部","AI-1","手动"),journal.blame(doc))
                val newer=first.copy(project="other",call="另一项目")
                journal.save(newer,doc,before,before+"D\n")
                assertEquals(listOf("AI-2","外部","AI-1","手动","另一项目"),journal.blame(doc))
                assertEquals(4,journal.changes("coffee").size)
                assertEquals(1,journal.changes("other").size)
                assertEquals(setOf("fix","theme",""),journal.changes("coffee").map {it.owner.thread}.toSet())
                assertEquals("unrelated",journal.read(other))
                assertFalse(File(space.roots.getValue("Documents"),".git").exists())
            }
        }
    }
    @Test fun guardedUndoAndDelete(){
        ProbeSpace(context).use {space->space.open().use {journal->
            journal.save(first,doc,null,base)
            journal.save(second,doc,base,patch)
            val changes=journal.changes("coffee")
            assertTrue(runCatching {journal.undo(changes.first(),first)}.isFailure)
            journal.undo(changes.last(),second.copy(call="undo"))
            assertEquals(base,journal.read(doc))
            assertEquals(List(3){"AI-1"},journal.blame(doc))
            journal.save(second,doc,base,null)
            assertNull(journal.read(doc))
            journal.undo(journal.changes("coffee").last(),manual)
            assertEquals(base,journal.read(doc))
            File(space.roots.getValue("Documents"),"Main.kt").writeText("user")
            assertTrue(runCatching {journal.undo(journal.changes("coffee").last(),manual)}.isFailure)
            assertEquals("user",journal.read(doc))
            assertTrue(runCatching {journal.save(first,"Private/../escape.kt",null,"test")}.isFailure)
        }}
    }
    @Test fun reverseOnlyAnOlderIndependentEdit(){
        ProbeSpace(context).use {space->space.open().use {journal->
            val old="title\ntheme = day\nlineHeight = 1.2\nmargin = 12\n"
            File(space.roots.getValue("Documents"),"Main.kt").writeText(old)
            val applied=old.replace("day","night")
            val shifted="intro\n"+applied
            val final=shifted.replace("12","20")
            journal.save(first,doc,old,applied)
            journal.save(second,doc,applied,shifted)
            journal.save(manual,doc,shifted,final)
            journal.undoEarlier(journal.changes("coffee").first(),first.copy(call="撤销"))
            assertEquals(final.replace("night","day"),journal.read(doc))
            assertEquals(listOf("AI-2","原有","原有","原有","手动"),journal.blame(doc))
        }}
    }
    @Test fun overlappingOrReeditedLinesBlockAutomaticReversal(){
        ProbeSpace(context).use {space->space.open().use {journal->
            File(space.roots.getValue("Documents"),"Main.kt").writeText(base)
            journal.save(first,doc,base,patch)
            val change=journal.changes("coffee").first()
            val other=patch.replace("X","Y")
            journal.save(second,doc,patch,other)
            assertTrue(runCatching {journal.undoEarlier(change,first)}.isFailure)
            assertEquals(other,journal.read(doc))
            journal.save(manual,doc,other,patch)
            assertTrue(runCatching {journal.undoEarlier(change,first)}.isFailure)
            assertEquals(patch,journal.read(doc))
            assertEquals(3,journal.changes("coffee").size)
        }}
    }
    @Test fun reopenAcrossInterruptedWrites(){
        ProbeSpace(context).use {space->
            val ids=space.open().use {journal->
                val a=journal.save(first,doc,null,base,ProbeJournal.Interrupt.BeforeWrite)
                val b=journal.save(first,other,null,patch,ProbeJournal.Interrupt.AfterWrite)
                val c=journal.save(first,"Private/third.txt",null,"ours",ProbeJournal.Interrupt.AfterWrite)
                listOf(a,b,c)
            }
            File(space.roots.getValue("Private"),"third.txt").writeText("external")
            space.open().use {journal->
                journal.recover()
                journal.recover()
                assertEquals(listOf("aborted","recovered","conflict"),ids.map(journal::state))
                assertEquals("external",journal.read("Private/third.txt"))
                assertTrue(journal.changes("coffee").isEmpty())
            }
        }
    }
    @Test fun untouchedFilesStayOutsideTheJournal(){
        ProbeSpace(context).use {space->
            val untouched=File(space.roots.getValue("Private"),"unrelated").also {check(it.mkdir())}
            repeat(1000){check(File(untouched,"file-$it").createNewFile())}
            space.open().use {journal->
                val elapsed=mutableListOf<Long>()
                val body="val x = 1234\n".repeat(300)
                repeat(32){i->
                    val start=SystemClock.elapsedRealtimeNanos()
                    journal.save(first.copy(turn=i+1),doc,if(i==0)null else body+(i-1),body+i)
                    elapsed.add((SystemClock.elapsedRealtimeNanos()-start)/1000)
                }
                val start=SystemClock.elapsedRealtimeNanos()
                assertEquals(32,journal.changes("coffee").size)
                val queryUs=(SystemClock.elapsedRealtimeNanos()-start)/1000
                val r=SystemClock.elapsedRealtimeNanos()
                val recent=journal.recent("coffee")
                val recentUs=(SystemClock.elapsedRealtimeNanos()-r)/1000
                assertEquals((32 downTo 1).toList(),recent.map {it.turn})
                assertEquals(1,journal.recent("coffee",1).size)
                val t=SystemClock.elapsedRealtimeNanos()
                assertEquals(301,journal.blame(doc).size)
                val blameUs=(SystemClock.elapsedRealtimeNanos()-t)/1000
                assertEquals(setOf(doc),journal.targetsRead)
                val bulk=mutableListOf<Long>()
                val meta=mutableListOf<Long>()
                repeat(13){pass->
                    for(keysOnly in listOf(pass%2==0,pass%2!=0)){
                        val stamp=SystemClock.elapsedRealtimeNanos()
                        val count=if(keysOnly)journal.recent("coffee").size else journal.changes("coffee").size
                        val micros=(SystemClock.elapsedRealtimeNanos()-stamp)/1000
                        if(pass>0)(if(keysOnly)meta else bulk).add(micros)
                        assertEquals(32,count)
                    }
                }
                elapsed.sort()
                Log.i("WorkspaceProbe","n=32 bytes=3902 untouched=1000 paths=1 saveP50us="+elapsed[15]+
                    " saveP95us="+elapsed[30]+" historyUs=$queryUs recentUs=$recentUs blameUs=$blameUs"+
                    " warmAllUs="+bulk.sorted()[5]+" warmListUs="+meta.sorted()[5])
            }
        }
    }
    @Test fun optionalSharedStorageRoundTrip(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("probeShared")=="yes")
        assumeTrue(android.os.Build.VERSION.SDK_INT>=30)
        check(Environment.isExternalStorageManager())
        ProbeSpace(context,true).use {space->space.open().use {journal->
            for(path in listOf(doc,other,"Private/Main.kt")){
                journal.save(first,path,null,base)
                journal.save(second,path,base,patch)
                assertEquals(listOf("AI-1","AI-2","AI-1"),journal.blame(path))
                journal.undo(journal.changes("coffee").last(),manual)
                assertEquals(base,journal.read(path))
            }
            assertEquals(3,journal.targetsRead.size)
            assertEquals(9,journal.changes("coffee").size)
        }}
    }
}

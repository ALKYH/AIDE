package com.alky.aide

import com.alky.aide.engine.ExecutionContext
import com.alky.aide.engine.FileSignal
import com.alky.aide.engine.TaskKind
import com.alky.aide.engine.TaskRecord
import com.alky.aide.engine.TaskStage
import com.alky.aide.engine.WorkEvent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** Private task log. It deliberately excludes prompts, credentials, arguments and tool output. */
internal class TaskStore(app:Context,filename:String="task-ledger.db"):SQLiteOpenHelper(app,File(app.noBackupFilesDir,filename).path,null,3){
    init {setWriteAheadLoggingEnabled(true)}
    override fun onCreate(db:SQLiteDatabase){
        createLog(db)
        createCheckpoints(db)
        db.execSQL("""CREATE TABLE tasks(id TEXT PRIMARY KEY,project TEXT,thread TEXT,turn TEXT,
            flow TEXT,run TEXT,callId TEXT,background INTEGER,kind TEXT,name TEXT,stage TEXT,started INTEGER,
            updated INTEGER,parent TEXT,bytes INTEGER,changes INTEGER)""")
        db.execSQL("CREATE INDEX task_project ON tasks(project,started)")
        db.execSQL("CREATE INDEX task_run ON tasks(project,run)")
        db.execSQL("CREATE TABLE files(task TEXT,path TEXT,signal TEXT,size INTEGER,PRIMARY KEY(task,path))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2)createLog(db)
        if(oldVersion<3)createCheckpoints(db)
    }
    private fun createCheckpoints(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE checkpoints(task TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE checkpoint_effects(task TEXT, digest TEXT NOT NULL, PRIMARY KEY(task,digest))")
    }
    fun bookmark(id:String):TurnCheckpoint?=readableDatabase.rawQuery(
        "SELECT value FROM checkpoints WHERE task=?",arrayOf(id)).use {c->
        if(c.moveToFirst())TurnCheckpoint.decode(c.getString(0)) else null
    }
    fun effects(id:String):Set<String> = readableDatabase.rawQuery(
        "SELECT digest FROM checkpoint_effects WHERE task=?",arrayOf(id)).use {cursor->
        buildSet { while(cursor.moveToNext())add(cursor.getString(0)) }
    }
    fun saveBookmark(id:String,mark:TurnCheckpoint,previous:String?=null,effect:String?=null){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(previous!=null){
                check(db.delete("checkpoints","task=?",arrayOf(previous))==1){"断点已被使用"}
                db.execSQL("UPDATE checkpoint_effects SET task=? WHERE task=?",arrayOf(id,previous))
                for(digest in mark.effects)db.execSQL("INSERT OR IGNORE INTO checkpoint_effects VALUES(?,?)",arrayOf(id,digest))
            }
            if(!effect.isNullOrEmpty())db.execSQL("INSERT OR IGNORE INTO checkpoint_effects VALUES(?,?)",arrayOf(id,effect))
            db.execSQL("""INSERT OR REPLACE INTO checkpoints(task,value)
                SELECT id,? FROM tasks WHERE id=? AND kind='Conversation' AND stage NOT IN
                ('Completed','Failed','Interrupted','Cancelled')""",arrayOf(mark.encode(),id))
            check(db.compileStatement("SELECT changes()").use {it.simpleQueryForLong()}==1L){"无法写入任务断点"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun createLog(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE stages(task TEXT,stage TEXT,time INTEGER)")
        db.execSQL("CREATE INDEX stage_task ON stages(task)")
    }
    override fun onOpen(db:SQLiteDatabase){
        super.onOpen(db)
        // A process death cannot implicitly re-submit an earlier side effect.
        val ended=TaskStage.entries.filter {it.terminal}.joinToString(","){"'"+it.name+"'"}
        db.execSQL("INSERT INTO stages SELECT id,'Interrupted',? FROM tasks WHERE stage NOT IN ($ended)",arrayOf(System.currentTimeMillis()))
        db.execSQL("UPDATE tasks SET stage='Interrupted' WHERE stage NOT IN ($ended)")
    }
    fun put(record:TaskRecord,event:WorkEvent?) {
        val id=record.context.taskId
        writableDatabase.beginTransactionNonExclusive()
        try{
            val db=writableDatabase
            with(record){
                db.execSQL("INSERT OR REPLACE INTO tasks VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any>(id,context.projectId,context.conversationId,context.turnId,context.workflowId,context.runId,
                        context.toolCallId,if(context.background)1 else 0,kind.name,name,stage.name,started,updated,parent,bytes,changes))
            }
            if(event==null)db.execSQL("INSERT INTO stages VALUES(?,?,?)",arrayOf<Any>(id,record.stage.name,record.updated))
            if(event!=null)db.execSQL("INSERT OR REPLACE INTO files VALUES(?,?,?,?)",
                arrayOf<Any>(id,event.path,event.signal.name,event.bytes))
            if(record.kind==TaskKind.Conversation && record.stage==TaskStage.Completed){
                db.delete("checkpoints","task=?",arrayOf(id))
                db.delete("checkpoint_effects","task=?",arrayOf(id))
            }
            if(record.kind!=TaskKind.Tool && record.stage.terminal){
                // A long-running parent starts before every child. The normal age
                // cutoff must not discard a recent interruption or its action ledger.
                db.execSQL("""DELETE FROM tasks WHERE rowid IN (SELECT rowid FROM tasks WHERE project=? AND
                    stage IN ('Completed','Failed','Cancelled','Interrupted') ORDER BY started DESC LIMIT -1 OFFSET 5000)
                    AND id NOT IN (SELECT task FROM checkpoints JOIN tasks ON tasks.id=checkpoints.task
                        WHERE project=? ORDER BY updated DESC,tasks.rowid DESC LIMIT 40)""",
                    arrayOf(record.context.projectId,record.context.projectId))
                if(db.compileStatement("SELECT changes()").use {it.simpleQueryForLong()}>0){
                    db.execSQL("DELETE FROM checkpoint_effects WHERE NOT EXISTS(SELECT 1 FROM tasks WHERE tasks.id=checkpoint_effects.task)")
                    db.execSQL("DELETE FROM checkpoints WHERE NOT EXISTS(SELECT 1 FROM tasks WHERE tasks.id=checkpoints.task)")
                    db.execSQL("DELETE FROM files WHERE NOT EXISTS(SELECT 1 FROM tasks WHERE tasks.id=files.task)")
                    db.execSQL("DELETE FROM stages WHERE NOT EXISTS(SELECT 1 FROM tasks WHERE tasks.id=stages.task)")
                }
            }
            db.setTransactionSuccessful()
        }finally{writableDatabase.endTransaction()}
    }
    fun records(project:String,run:String?=null,query:String="",task:String?=null):List<TaskRecord>{
        val filter=when{
            task!=null->"project=? AND id=?"
            run!=null->"project=? AND run=? ORDER BY started DESC,rowid DESC"
            // Keep interrupted parents discoverable even after thousands of child calls.
            query.isEmpty()->"""project=? AND (rowid IN (SELECT rowid FROM tasks WHERE project=?
                ORDER BY started DESC,rowid DESC LIMIT 250) OR id IN
                (SELECT task FROM checkpoints JOIN tasks ON tasks.id=checkpoints.task WHERE project=?
                ORDER BY updated DESC,tasks.rowid DESC LIMIT 40)) ORDER BY started DESC,rowid DESC"""
            else->"""project=? AND (instr(lower(name),lower(?))>0 OR EXISTS (
                SELECT 1 FROM files WHERE files.task=tasks.id AND instr(lower(files.path),lower(?))>0))
                ORDER BY started DESC,rowid DESC LIMIT 250"""
        }
        val args=when{
            task!=null->arrayOf(project,task)
            run!=null->arrayOf(project,run)
            query.isEmpty()->arrayOf(project,project,project)
            else->arrayOf(project,query,query)
        }
        return readableDatabase.rawQuery("SELECT * FROM tasks WHERE "+filter,args).use {c->
            buildList {
                while(c.moveToNext()){
                    val owner=ExecutionContext(c.getString(1),c.getString(2),c.getString(3),c.getString(0),
                        c.getString(4),c.getString(5),c.getString(6),c.getInt(7)!=0)
                    add(TaskRecord(owner,TaskKind.valueOf(c.getString(8)),c.getString(9),TaskStage.valueOf(c.getString(10)),
                        c.getLong(11),c.getLong(12),c.getString(13),c.getLong(14),c.getInt(15)))
                }
            }
        }
    }
    // A turn can have more than 40 stage transitions. Read the parent row
    // directly so pauses, tool calls and permission waits are included once.
    fun turnDuration(id:String):Long?=readableDatabase.rawQuery(
        "SELECT started,updated,stage FROM tasks WHERE id=? AND kind=?",
        arrayOf(id,TaskKind.Conversation.name)).use {row->
        if(!row.moveToFirst())return null
        val stage=TaskStage.valueOf(row.getString(2))
        if(!stage.terminal || stage==TaskStage.Interrupted)return null
        (row.getLong(1)-row.getLong(0)).takeIf {it>=0L}
    }
    fun log(task:String)=readableDatabase.rawQuery("SELECT stage,time FROM stages WHERE task=? ORDER BY rowid DESC LIMIT 40",arrayOf(task)).use {c->
        buildList {while(c.moveToNext())add(TaskStage.valueOf(c.getString(0)) to c.getLong(1))}.asReversed()
    }
    // Read through previous continuations without attributing their edits to this turn.
    private val ancestry = """
        WITH RECURSIVE previous(id,project,thread,parent) AS (
            SELECT id,project,thread,parent FROM tasks WHERE id=? AND kind='Conversation'
            UNION
            SELECT t.id,t.project,t.thread,t.parent FROM tasks t JOIN previous p ON t.id=p.parent
            WHERE t.project=p.project AND t.thread=p.thread AND t.kind='Conversation'
        )
    """.trimIndent()
    fun earlierTurns(task:String):Set<String> = readableDatabase.rawQuery(
        "$ancestry SELECT tasks.turn FROM tasks JOIN previous p ON tasks.id=p.id",arrayOf(task)
    ).use {cursor->buildSet {while(cursor.moveToNext())add(cursor.getString(0))}}
    fun earlierPaths(task:String):List<String> = readableDatabase.rawQuery(ancestry+"""
        SELECT f.path FROM previous p JOIN files f ON f.task=p.id
        GROUP BY f.path ORDER BY MAX(f.rowid) DESC LIMIT 128
    """,arrayOf(task)).use {cursor->buildList {while(cursor.moveToNext())add(cursor.getString(0))}}
    // Files are INSERT OR REPLACE rows, so a fresh event receives a new rowid
    // even for two writes of the same size. These markers are turn-local only.
    fun outputVersions(task:String,paths:List<String>):Map<String,Long> {
        if(paths.isEmpty())return emptyMap()
        require(paths.size<=12)
        val args=arrayOf(task,FileSignal.Removed.name,*paths.toTypedArray())
        return readableDatabase.rawQuery(
            "SELECT path,rowid FROM files WHERE task=? AND signal<>? AND path IN ("+
                paths.joinToString(","){"?"}+")",args
        ).use {cursor->buildMap {while(cursor.moveToNext())put(cursor.getString(0),cursor.getLong(1))}}
    }
    fun files(task:String)=readableDatabase.rawQuery("SELECT path,signal,size FROM files WHERE task=? ORDER BY path",arrayOf(task)).use {c->
        buildList {while(c.moveToNext())add(WorkEvent(c.getString(0),FileSignal.valueOf(c.getString(1)),null,c.getLong(2)))}
    }
}

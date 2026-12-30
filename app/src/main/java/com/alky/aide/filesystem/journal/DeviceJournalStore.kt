package com.alky.aide

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

internal data class DeviceAuthor(
    val thread:String="",val turn:String="",val call:String="",val tool:String="手动编辑",val batch:String=""
)
internal data class DeviceChange(
    val id:Long,val path:String,val author:DeviceAuthor,val kind:String,val time:Long,
    val previousPath:String="",val undone:Boolean=false,val state:String="applied",
    val inverse:Long?=null,val directory:Boolean=false,val baselineEvent:Long?=null
)
internal data class DeviceLine(val number:Int,val text:String,val change:DeviceChange?)

private const val imageLimit=8*1024*1024
private const val blockSize=128*1024

/** Metadata is read independently from version bodies. The project is part of
 * every object key, even if two projects happen to contain identical bytes. */
private class JournalDatabase(context:Context):SQLiteOpenHelper(
    context,File(context.noBackupFilesDir,"device-changes.db").path,null,1
){
    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db:SQLiteDatabase){
        db.rawQuery("PRAGMA synchronous=FULL",null).use {it.moveToFirst()}
    }
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE events(
            id INTEGER PRIMARY KEY AUTOINCREMENT, project TEXT NOT NULL, path TEXT NOT NULL,
            previous TEXT NOT NULL, identity TEXT NOT NULL, oldIdentity TEXT NOT NULL,
            thread TEXT NOT NULL, turn TEXT NOT NULL, call TEXT NOT NULL, batch TEXT NOT NULL,
            tool TEXT NOT NULL, kind TEXT NOT NULL, time INTEGER NOT NULL,
            directory INTEGER NOT NULL, beforeHash TEXT, afterHash TEXT, inverse INTEGER,
            state TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX by_project ON events(project,id)")
        db.execSQL("CREATE INDEX by_turn ON events(project,thread,turn,id)")
        db.execSQL("CREATE INDEX by_file ON events(identity,id)")
        db.execSQL("CREATE INDEX by_old_file ON events(oldIdentity,id)")
        db.execSQL("CREATE INDEX by_pending ON events(project,state,id)")
        db.execSQL("CREATE UNIQUE INDEX by_inverse ON events(inverse) WHERE state='applied' AND inverse IS NOT NULL")
        db.execSQL("""CREATE TABLE bodies(
            project TEXT NOT NULL, hash TEXT NOT NULL, part INTEGER NOT NULL, payload BLOB NOT NULL,
            PRIMARY KEY(project,hash,part)) WITHOUT ROWID""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        error("不支持的变更记录版本，请先升级 AIDE")
    }
}

private object JournalGate {
    @Volatile private var helper:JournalDatabase?=null
    fun database(context:Context)=(helper ?: synchronized(this){
        helper ?: JournalDatabase(context.applicationContext).also {helper=it}
    }).writableDatabase

    // The JVM guard prevents overlapping FileChannel locks within this process.
    // Unlike a database transaction, this lock also spans provider I/O. Neither
    // list reads nor the regular folder workspace take it.
    @Synchronized fun <T> exclusive(context:Context,action:()->T):T{
        return RandomAccessFile(File(context.noBackupFilesDir,"device-changes.lock"),"rw").use {file->
            val lock=file.channel.lock()
            try { action() } finally { lock.release() }
        }
    }
}

internal data class ChangeRecord(val info:DeviceChange,val before:String?,val after:String?)

private fun hash(bytes:ByteArray):String{
    val digits="0123456789abcdef"
    return buildString(64){
        for(b in MessageDigest.getInstance("SHA-256").digest(bytes)){
            append(digits[(b.toInt() ushr 4) and 15])
            append(digits[b.toInt() and 15])
        }
    }
}

internal class DeviceJournalStore(private val ws:Workspace){
    private val project=ws.projectId
    private val db get()=JournalGate.database(ws.context)
    fun <T> exclusive(action:()->T)=JournalGate.exclusive(ws.context,action)
    // A home key denotes a different ordinary folder in each project. Public
    // volumes and persisted tree roots are stable across project switches.
    private fun identity(path:String)=if(path.startsWith("home/"))"$project:$path" else path
    private val select="""SELECT id,path,thread,turn,call,tool,batch,kind,time,previous,
        EXISTS(SELECT 1 FROM events AS u WHERE u.inverse=e.id AND u.state='applied'),
        state,inverse,directory,beforeHash,afterHash FROM events AS e WHERE project=? AND """
    fun query(where:String,vararg params:String):List<ChangeRecord>{
        return db.rawQuery(select+where,arrayOf(project,*params)).use {c->buildList {
            while(c.moveToNext()){
                val author=DeviceAuthor(c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getString(6))
                val info=DeviceChange(c.getLong(0),c.getString(1),author,c.getString(7),c.getLong(8),c.getString(9),
                    c.getInt(10)!=0,c.getString(11),if(c.isNull(12))null else c.getLong(12),c.getInt(13)!=0)
                add(ChangeRecord(info,c.getString(14),c.getString(15)))
            }
        }}
    }

    fun record(id:Long)=checkNotNull(query("id=?",id.toString()).firstOrNull()){"本项目没有这条记录"}

    // Only the existence of other writers is shared across projects.
    fun otherWriter(path:String,id:Long):Boolean {
        val key=identity(path)
        return db.rawQuery("""SELECT 1 FROM events WHERE (identity=? OR oldIdentity=?)
            AND id>? AND project<>? AND state<>'aborted' LIMIT 1""",
            arrayOf(key,key,id.toString(),project)).use {it.moveToFirst()}
    }
    fun later(path:String,id:Long)=query("""(identity=? OR oldIdentity=?) AND id>?
        AND state<>'aborted' ORDER BY id""",identity(path),identity(path),id.toString())
    fun history(path:String,beforeId:Long)=query("""(identity=? OR oldIdentity=?) AND id<?
        AND state='applied' ORDER BY id DESC""",identity(path),identity(path),beforeId.toString())

    fun mark(id:Long,state:String){
        val values=ContentValues().apply {put("state",state)}
        check(db.update("events",values,"project=? AND id=? AND state IN ('pending','unavailable','recovered')",
            arrayOf(project,id.toString()))==1){"记录状态已变化，请刷新后重试"}
    }

    private fun transaction(action:(SQLiteDatabase)->Long):Long {
        val database=db
        database.beginTransactionNonExclusive()
        try {
            val id=action(database)
            database.setTransactionSuccessful()
            return id
        }finally{database.endTransaction()}
    }

    fun prepare(change:DeviceChange,old:ByteArray?,next:ByteArray?)=transaction {database->
        val e=ContentValues().apply {
            put("project",project)
            put("path",change.path)
            put("identity",identity(change.path))
            put("previous",change.previousPath)
            put("oldIdentity",identity(change.previousPath))
            put("kind",change.kind)
            put("directory",change.directory)
            put("time",change.time)
            put("thread",change.author.thread)
            put("turn",change.author.turn)
            put("call",change.author.call)
            put("batch",change.author.batch)
            put("tool",change.author.tool)
            put("beforeHash",store(database,old))
            put("afterHash",if(old===next)getAsString("beforeHash") else store(database,next))
            change.inverse?.let {put("inverse",it)}
            put("state","pending")
        }
        database.insertOrThrow("events",null,e)
    }

    /** Snapshots and pending metadata are in the same commit. Chunking keeps
     * every cursor row below CursorWindow limits, even for an 8 MiB image. */
    private fun store(database:SQLiteDatabase,value:ByteArray?):String? {
        if(value==null)return null
        require(value.size<=imageLimit){"文件超过 8 MiB，无法保存撤销版本"}
        val key=hash(value)
        if(database.rawQuery("SELECT 1 FROM bodies WHERE project=? AND hash=? LIMIT 1",
                arrayOf(project,key)).use {it.moveToFirst()})return key
        val output=ByteArrayOutputStream()
        val deflater=Deflater(Deflater.BEST_SPEED)
        try {DeflaterOutputStream(output,deflater).use {it.write(value)}} finally {deflater.end()}
        val encoded=output.toByteArray()
        for(start in encoded.indices step blockSize){
            val row=ContentValues().apply {
                put("project",project)
                put("hash",key)
                put("part",start/blockSize)
                put("payload",encoded.copyOfRange(start,minOf(start+blockSize,encoded.size)))
            }
            database.insertOrThrow("bodies",null,row)
        }
        return key
    }

    fun image(key:String?):ByteArray? {
        if(key==null)return null
        val compressed=ByteArrayOutputStream()
        db.rawQuery("SELECT payload FROM bodies WHERE project=? AND hash=? ORDER BY part",arrayOf(project,key)).use {c->
            while(c.moveToNext()){
                compressed.write(c.getBlob(0))
                check(compressed.size()<=imageLimit+blockSize){"历史版本过大"}
            }
        }
        val data=InflaterInputStream(compressed.toByteArray().inputStream()).use {input->
            val buffer=ByteArray(32768)
            val out=ByteArrayOutputStream()
            while(true){
                val size=input.read(buffer)
                if(size<0)break
                check(out.size()+size<=imageLimit){"历史版本过大"}
                out.write(buffer,0,size)
            }
            out.toByteArray()
        }
        check(hash(data)==key){"历史版本校验失败，已停止操作"}
        return data
    }

    fun clear()=transaction {database->
        check(!database.rawQuery("SELECT 1 FROM events WHERE project=? AND state IN ('pending','unavailable','recovered') LIMIT 1",
            arrayOf(project)).use {it.moveToFirst()}){"请先处理待恢复的操作"}
        database.delete("bodies","project=?",arrayOf(project))
        database.delete("events","project=?",arrayOf(project)).toLong()
    }
}

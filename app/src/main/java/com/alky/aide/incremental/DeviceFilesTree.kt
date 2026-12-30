package com.alky.aide

import com.alky.aide.engine.WorkEntry

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.InterruptedIOException
import java.util.UUID

/** Tree grants remain provider-backed. Look up each path component within its
 * actual parent. Never infer a document ID or a local path from the URI. */
internal class DeviceFilesTree(
    private val resolver:ContentResolver, private val tree:Uri,
    private val root:String, private val canWrite:Boolean
):DocumentSource{
    private val projection=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED)
    private val rootId=DocumentsContract.getTreeDocumentId(tree)
    private fun uri(id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private data class Doc(val id:String,val name:String,val mime:String,val flags:Int,val size:Long,val modified:Long){
        val directory get()=mime==Document.MIME_TYPE_DIR
        fun supports(flag:Int)=flags and flag!=0
        val deletable get()=supports(Document.FLAG_SUPPORTS_DELETE)
        val movable get()=supports(Document.FLAG_SUPPORTS_RENAME)
        val creatable get()=supports(Document.FLAG_DIR_SUPPORTS_CREATE)
        val readable get()=!supports(Document.FLAG_VIRTUAL_DOCUMENT) && !supports(Document.FLAG_PARTIAL)
    }

    private fun query(address:Uri):List<Doc>{
        val cursor=checkNotNull(resolver.query(address,projection,null,null,null)){"未能连接文件提供方"}
        return cursor.use {c->
            check(!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                c.extras.getString(DocumentsContract.EXTRA_ERROR)==null){"目录正在加载或不可用，请稍后刷新"}
            val columns=projection.map {c.getColumnIndexOrThrow(it)}
            buildList {
                while(c.moveToNext()){
                    if(Thread.interrupted())throw InterruptedIOException("浏览已取消")
                    add(Doc(checkNotNull(c.getString(columns[0])),c.getString(columns[1]).orEmpty(),
                        c.getString(columns[2]).orEmpty(),c.getInt(columns[3]),c.getLong(columns[4]),c.getLong(columns[5])))
                }
            }
        }
    }
    private fun rootDoc():Doc{
        val doc=query(uri(rootId)).singleOrNull()
        check(doc!=null && doc.directory && doc.id==rootId){"授权目录不存在，请重新授权"}
        return doc
    }
    private fun children(parent:Doc):List<Doc>{
        check(parent.directory){"不是文件夹"}
        return query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent.id))
    }
    private fun find(parent:Doc,name:String):Doc?{
        val matches=children(parent).filter {it.name==name}
        check(matches.size<=1){"此目录存在同名项目，请在系统文件管理器中先重命名"}
        return matches.singleOrNull()?.also {check(it.id!=rootId && it.id!=parent.id){"无效的文档标识"}}
    }
    private fun resolve(path:String):Doc?{
        require(path.substringBefore('/')==root)
        var node=rootDoc()
        val visited=mutableSetOf(rootId)
        for(name in path.split('/').drop(1)){
            require(deviceName(name))
            node=find(node,name) ?: return null
            check(visited.add(node.id)){"文件提供方返回了循环目录"}
        }
        return node
    }
    private fun folder(path:String)=checkNotNull(resolve(path)){"目录已移动或删除"}.also {check(it.directory){"请选择文件夹"}}
    private fun Doc.entry(path:String,parent:Doc?)=DeviceEntry(path,name,directory,size,modified,
        canWrite && readable && (if(directory)creatable else movable && deletable &&
            supports(Document.FLAG_SUPPORTS_WRITE) && parent?.creatable==true),
        if(readable)"" else "文件未就绪或需要转换",available=readable,
        deletable=canWrite && !directory && readable && deletable && movable && parent?.creatable==true &&
            supports(Document.FLAG_SUPPORTS_WRITE))

    fun rootEntry()=rootDoc().entry(root,null)
    override fun stat(path:String):WorkEntry? = resolve(path)?.takeIf {it.readable}?.let {
        WorkEntry(path,it.directory,if(it.directory)0L else it.size,it.modified)
    }

    override fun list(path:String):List<DeviceEntry>{
        val parent=folder(path)
        return children(parent).filter {deviceName(it.name) && it.id!=parent.id && it.id!=rootId}
            .groupBy {it.name}.map {(name,items)->
                val entry=items.first().entry("$path/$name",parent)
                if(items.size==1)entry else entry.copy(detail="同名文件，请先在系统中重命名",available=false,writable=false,deletable=false)
            }
    }

    private fun bytes(doc:Doc):ByteArray{
        check(!doc.directory && doc.readable && doc.size<=deviceFileLimit){"请选择可读取的普通文件，最大 8 MiB"}
        return checkNotNull(resolver.openInputStream(uri(doc.id))){"提供方无法读取此文件"}.deviceBytes().also {
            if(doc.size>0)check(it.size.toLong()==doc.size){"文档读取不完整，请刷新"}
        }
    }
    override fun read(path:String):ByteArray?=resolve(path)?.let(::bytes)

    private fun create(parent:Doc,mime:String,name:String):Doc{
        check(parent.creatable && canWrite){"目录未授予创建权限"}
        check(find(parent,name)==null){"同名文件已存在"}
        val created=checkNotNull(DocumentsContract.createDocument(resolver,uri(parent.id),mime,name)){"文件创建失败"}
        val id=DocumentsContract.getDocumentId(created)
        val file=checkNotNull(children(parent).singleOrNull {it.id==id}){"请刷新目录并核对新建的文件"}
        check(file.name==name){"提供方改变了文件名，请检查 "+file.name}
        return file
    }

    fun mkdir(path:String){
        val name=path.substringAfterLast('/')
        require(deviceName(name))
        check(create(folder(path.substringBeforeLast('/')),Document.MIME_TYPE_DIR,name).directory)
    }

    private fun remove(file:Doc){
        check(canWrite && !file.directory && file.deletable){"提供方不支持删除此文件"}
        check(DocumentsContract.deleteDocument(resolver,uri(file.id))){"提供方未确认删除"}
    }

    private fun rename(parent:Doc,file:Doc,name:String):Doc{
        check(file.movable && canWrite && find(parent,name)==null){"不能安全重命名，请刷新目录"}
        val result=checkNotNull(DocumentsContract.renameDocument(resolver,uri(file.id),name)){"提供方未确认重命名"}
        val renamed=find(parent,name)
        check(renamed!=null && renamed.id==DocumentsContract.getDocumentId(result)){"重命名结果不一致，请刷新目录"}
        return renamed
    }

    /** No generic provider guarantees atomic replacement. Prepare and verify
     * a sibling before touching the original, then retain the old document
     * until the published bytes are verified. Never truncate a live document. */
    fun replace(path:String,expected:ByteArray?,next:ByteArray?){
        val name=path.substringAfterLast('/')
        require(deviceName(name))
        val parent=folder(path.substringBeforeLast('/'))
        fun checked():Doc?{
            val file=find(parent,name)
            check(expected.contentEquals(file?.let(::bytes))){"文档已在其他位置改变，请刷新后重试"}
            return file
        }
        val initial=checked()
        if(expected.contentEquals(next))return
        check(canWrite){"授权目录只读"}
        if(next==null){
            check(initial!=null && initial.entry(path,parent).deletable){"提供方不支持可恢复的删除操作"}
            remove(initial)
            check(find(parent,name)==null){"提供方未完成删除"}
            return
        }
        check(initial==null || initial.entry(path,parent).writable){"无法安全替换文件，请另存副本"}
        val extension=name.substringAfterLast('.',"").lowercase()
        val suffix=if(extension.length in 1..24)".$extension" else ""
        val mime=initial?.mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        val token=UUID.randomUUID().toString()
        val stage=create(parent,mime,"AIDE-pending-$token$suffix")
        var pending=true
        var backup:Doc?=null
        try {
            check(stage.movable && stage.deletable && stage.supports(Document.FLAG_SUPPORTS_WRITE)){
                if(stage.deletable)"此提供方不支持安全写入，请选择其他目录"
                else "提供方不支持删除临时文件，请检查 "+stage.name
            }
            checkNotNull(resolver.openOutputStream(uri(stage.id),"wt")){"无法向提供方写入"}.use {it.write(next)}
            val staged=find(parent,stage.name)
            check(staged!=null && staged.id==stage.id && bytes(staged).contentEquals(next)){"提供方未能保存完整内容"}
            check(checked()?.id==initial?.id){"文档已被替换，请刷新"}
            if(initial!=null){
                backup=rename(parent,initial,"AIDE-backup-$token$suffix")
                check(bytes(backup).contentEquals(expected)){"原文档在写入期间发生变化"}
            }
            val published=rename(parent,staged,name)
            pending=false
            check(bytes(published).contentEquals(next)){"提供方写入后校验失败，原件已保留"}
            if(backup!=null && bytes(backup).contentEquals(expected))remove(backup)
        }catch(e:Exception){
            if(backup!=null){
                val restored=runCatching {rename(parent,backup,name)}
                if(restored.isFailure)throw IllegalStateException("写入未完成，请检查保留的原件 "+backup.name,e)
            }
            throw e
        }finally {
            if(pending)runCatching {
                val actual=find(parent,stage.name)
                if(actual!=null && actual.id==stage.id && actual.deletable)remove(actual)
            }
        }
    }
}

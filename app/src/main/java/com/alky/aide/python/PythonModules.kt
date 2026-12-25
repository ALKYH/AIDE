package com.alky.aide

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Entries only become paths in the isolate's MEMFS. Never unpack on the host. */
internal object PythonModules {
    const val LIMIT=256*1024
    private val source=Regex("""(?:[A-Za-z_][A-Za-z0-9_]*/)*[A-Za-z_][A-Za-z0-9_]*\.py""")
    private fun root(file:String)=file.substringBefore('/').removeSuffix(".py")
    fun names(files:Map<String,String>)=files.keys.map(::root).distinct().sorted()

    fun parse(name:String,input:InputStream):Map<String,String>{
        val data=input.bounded(1024*1024)
        val files=linkedMapOf<String,String>()
        if(name.endsWith(".py")){
            files[name]=data.decodeToString(throwOnInvalidSequence=true)
        }else{
            require(name.endsWith(".zip",true) || name.endsWith(".whl",true)){"请选择 .py、.zip 或纯 Python .whl"}
            var remaining=LIMIT
            var entries=0
            ZipInputStream(data.inputStream()).use {zip->
                while(true){
                    val entry=zip.nextEntry ?: break
                    val path=entry.name
                    require(++entries<=256 && path.length<=240 && '\\' !in path &&
                        path.removeSuffix("/").split('/').none {it in listOf("",".","..")}){"压缩包目录无效或条目过多"}
                    // Count skipped metadata and directories against the inflated limit too.
                    val bytes=zip.bounded(remaining)
                    remaining-=bytes.size
                    if(entry.isDirectory || path.substringBefore('/').endsWith(".dist-info"))continue
                    if(path.endsWith(".py")){
                        require(path !in files){"压缩包内有重复文件"}
                        files[path]=bytes.decodeToString(throwOnInvalidSequence=true)
                    }else require(path.substringAfterLast('/').lowercase().let {
                        it.startsWith("license") || it.startsWith("readme") || it.endsWith(".pyi") || it=="py.typed"
                    }){"仅支持纯 Python 源码包，请移除非源码文件或原生扩展"}
                }
            }
        }
        require(files.isNotEmpty()){"没有可导入的 Python 模块"}
        return validate(files)
    }

    fun validate(files:Map<String,String>):Map<String,String>{
        require(files.size<=128 && files.values.sumOf {it.toByteArray().size}<=LIMIT){"项目扩展最多 128 个文件、256 KiB"}
        for((path,code) in files){
            require(path.length<=192 && path.count {it=='/'}<12 && source.matches(path) &&
                path!="__init__.py" && '\u0000' !in code){"请使用有效的模块名和 UTF-8 .py 源码"}
            var parent=path.substringBeforeLast('/',"")
            while(parent.isNotEmpty()){
                require("$parent/__init__.py" in files && "$parent.py" !in files){"包目录需要 __init__.py，且不能与模块同名"}
                parent=parent.substringBeforeLast('/',"")
            }
        }
        return files
    }

    fun without(files:Map<String,String>,name:String)=files.filterKeys {root(it)!=name}
    fun merge(existing:Map<String,String>,added:Map<String,String>):Map<String,String>{
        val duplicate=names(existing).intersect(names(added).toSet())
        require(duplicate.isEmpty()){"请先移除同名扩展 · "+duplicate.joinToString()}
        return validate(existing+added)
    }

    private fun InputStream.bounded(limit:Int):ByteArray{
        val out=ByteArrayOutputStream()
        val chunk=ByteArray(8192)
        while(true){
            val n=read(chunk)
            if(n<0)break
            require(out.size()+n<=limit){"扩展包超过大小限制"}
            out.write(chunk,0,n)
        }
        return out.toByteArray()
    }
}

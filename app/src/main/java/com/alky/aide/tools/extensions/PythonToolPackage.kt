package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private val toolScopes=setOf("file.read","file.write")
private val toolRelease=Regex("""(?:0|[1-9]\d{0,6})\.(?:0|[1-9]\d{0,6})\.(?:0|[1-9]\d{0,6})""")

/** Metadata never changes the PythonAction schema seen by model tools. */
internal data class PythonToolPackage(
    val action:PythonAction,
    val version:String="1.0.0",
    val permissions:Set<String> = toolScopes,
    val requirements:String="",
    val readme:String="# "+action.name+"\n\n"+action.description+"\n",
    val fixtures:Map<String,String> = emptyMap()
) {
    init {
        require(toolRelease.matches(version)){"工具版本请用数字 major.minor.patch"}
        require(toolScopes.containsAll(permissions)){"存在不支持的权限声明"}
        require(requirements.toByteArray().size<=2048 && requirements.lineSequence().all {line->
            val text=line.trim()
            text.isEmpty() || Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,63}(?:==[A-Za-z0-9.+_-]{1,48})?""").matches(text)
        }){"依赖只允许包名或精确版本，一行一项"}
        require(readme.toByteArray().size<=16*1024 && '\u0000' !in readme){"说明文件超过限制"}
        require(fixtures.size<=3 && fixtures.all {(name,args)->
            name!="sample" && Regex("[a-z][a-z0-9_]{0,31}").matches(name) && args.toByteArray().size<=2048
        }){"仅支持 3 个附加测试，每个最多 2 KiB"}
    }
    fun nextVersion():String {
        val values=version.split('.').map(String::toInt).toMutableList()
        for(i in values.indices.reversed()){
            if(values[i]<9_999_999){
                values[i]++
                return values.joinToString(".")
            }
            values[i]=0
        }
        error("版本号已达上限，请导出后更换工具名")
    }
    fun newerThan(previous:PythonToolPackage):Boolean {
        val before=previous.version.split('.').map(String::toInt)
        for((i,field) in version.split('.').withIndex()){
            val value=field.toInt()
            if(value!=before[i])return value>before[i]
        }
        return false
    }
    fun encode():JSONObject=action.json().put("version",version)
        .put("permissions",JSONArray(permissions.sorted()))
        .put("requirements",requirements).put("readme",readme).put("fixtures",JSONObject(fixtures))

    companion object {
        fun decode(row:JSONObject):PythonToolPackage {
            val action=PythonAction.parse(row)
            if(!row.has("version"))return PythonToolPackage(action)
            val permissions=row.getJSONArray("permissions")
            val fixtures=row.getJSONObject("fixtures")
            return PythonToolPackage(action,row.getString("version"),
                List(permissions.length()){permissions.getString(it)}.toSet(),row.getString("requirements"),
                row.getString("readme"),fixtures.keys().asSequence().associateWith {fixtures.getString(it)})
        }
    }
}

internal data class ToolVersions(val current:PythonToolPackage,val history:List<PythonToolPackage> = emptyList()) {
    fun encode():JSONObject=current.encode().put("history",JSONArray(history.map {it.encode()}))
    fun restore(item:PythonToolPackage):PythonToolPackage {
        require(item in history){"该历史版本已失效"}
        return item.copy(version=current.nextVersion(),action=item.action.copy(enabled=current.action.enabled))
    }

    companion object {
        fun decode(row:JSONObject):ToolVersions {
            val prior=row.optJSONArray("history") ?: JSONArray()
            val now=PythonToolPackage.decode(row)
            val history=List(prior.length()){PythonToolPackage.decode(prior.getJSONObject(it))}
            require(history.size<=3 && history.all {it.action.name==now.action.name})
            return ToolVersions(now,history)
        }
    }
}

/** No extraction on the device filesystem. A tool archive is data until a user
 * separately reviews its contents, tests it and chooses to register it. */
internal object ToolArchive {
    private val fixed=mapOf("tool.json" to 4096,"main.py" to 24576,"README.md" to 16384,"requirements.txt" to 2048)
    private val fixture=Regex("""tests/([a-z][a-z0-9_]{0,31})\.json""")
    private val fields=setOf("schema","id","description","version","runtime","entry","permissions")

    private fun InputStream.takeBounded(limit:Int):ByteArray{
        val output=ByteArrayOutputStream()
        val buffer=ByteArray(4096)
        while(true){
            val n=read(buffer)
            if(n<0)break
            require(n>0 && output.size()+n<=limit){"工具包或条目过大"}
            output.write(buffer,0,n)
        }
        return output.toByteArray()
    }

    private fun String.checkedObject():JSONObject {
        // Bound parser recursion before passing untrusted JSON to the system parser.
        var depth=0
        var quote=false
        var escape=false
        for(c in this){
            if(escape)escape=false
            else if(quote && c=='\\')escape=true
            else if(c=='"')quote=!quote
            else if(!quote){
                if(c=='[' || c=='{')depth++
                if(c==']' || c=='}')depth--
                require(depth in 0..24 && c!='/' && c!='#' && c!='\''){"请提供标准 JSON 对象"}
            }
        }
        require(!quote && depth==0 && trim().startsWith("{") && trim().endsWith("}")){"请提供标准 JSON 对象"}
        val parser=org.json.JSONTokener(this)
        val value=parser.nextValue()
        require(value is JSONObject && parser.nextClean()=='\u0000'){"JSON 对象含额外内容"}
        return value
    }

    fun parse(input:InputStream):PythonToolPackage {
        val entries=linkedMapOf<String,String>()
        var testDirectory=false
        ZipInputStream(ByteArrayInputStream(input.takeBounded(96*1024))).use {zip->
            while(true){
                val entry=zip.nextEntry ?: break
                val name=entry.name
                if(name=="tests/" && !testDirectory){
                    require(zip.read()==-1)
                    testDirectory=true
                    continue
                }
                val limit=fixed[name] ?: if(fixture.matches(name))2048 else error("工具包包含未知条目")
                require(entries.size<8 && name !in entries && entry.size<=limit){"条目过多、重复或超限"}
                val text=zip.takeBounded(limit).decodeToString(throwOnInvalidSequence=true)
                require('\u0000' !in text){"文件必须是 UTF-8 文本"}
                entries[name]=text
                zip.closeEntry()
            }
        }
        require(entries.keys.containsAll(fixed.keys) && "tests/sample.json" in entries){"工具包缺少必要文件"}
        val meta=entries.getValue("tool.json").checkedObject()
        require(meta.keys().asSequence().toSet()==fields && meta.get("schema")==1 &&
            meta.get("runtime")=="python" && meta.get("entry")=="main.py"){"不支持的工具格式"}
        val scopes=meta.getJSONArray("permissions")
        val permissions=List(scopes.length()){scopes.get(it) as String}.toSet()
        require(scopes.length()==permissions.size){"重复的权限声明"}
        val tests=entries.filterKeys(fixture::matches).mapKeys {it.key.removePrefix("tests/").removeSuffix(".json")}
        tests.values.forEach {it.checkedObject()}
        val action=PythonAction(meta.get("id") as String,meta.get("description") as String,
            entries.getValue("main.py"),tests.getValue("sample"))
        return PythonToolPackage(action,meta.get("version") as String,permissions,entries.getValue("requirements.txt"),
            entries.getValue("README.md"),tests-"sample")
    }

    fun export(item:PythonToolPackage):ByteArray {
        val bytes=ByteArrayOutputStream()
        val action=item.action
        val manifest=JSONObject().put("schema",1).put("id",action.name).put("description",action.description)
            .put("version",item.version).put("entry","main.py").put("runtime","python")
            .put("permissions",JSONArray(item.permissions.sorted()))
        ZipOutputStream(bytes).use {zip->
            fun entry(name:String,content:String){
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            entry("tool.json",manifest.toString(2))
            entry("main.py",action.source)
            entry("README.md",item.readme)
            entry("requirements.txt",item.requirements)
            entry("tests/sample.json",action.sample)
            item.fixtures.forEach {(name,input)->entry("tests/$name.json",input)}
        }
        val result=bytes.toByteArray()
        check(parse(ByteArrayInputStream(result))==item.copy(action=action.copy(enabled=true))){"工具包校验失败"}
        return result
    }
}

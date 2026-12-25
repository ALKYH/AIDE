package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

internal const val schemeFormat = "aide://schemas/toolchain/v1"
internal enum class SchemeEngine(val wire:String,val title:String) {
    Android("android","Android"), Python("micropython","MicroPython 沙箱"), Termux("termux","Termux")
}

internal data class SchemeStep(val title:String,val args:List<String>)
internal data class ToolchainScheme(val id:String,val name:String,val engine:SchemeEngine,
    val steps:List<SchemeStep>,val outputs:List<String> = emptyList(),val ui:SchemeUi?=null) {
    fun json():String = JSONObject().put("scheme",schemeFormat).put("id",id).put("name",name)
        .put("engine",engine.wire).put("steps",JSONArray().apply {
            for(step in steps)put(JSONObject().put("name",step.title).put("args",JSONArray(step.args)))
        }).put("outputs",JSONArray(outputs)).apply {ui?.let {put("ui",it.json())}}.let {doc->
            val pretty=doc.toString(2)
            if(pretty.toByteArray().size<=32768)pretty else doc.toString().also {
                require(it.toByteArray().size<=32768){"保存后的方案超过 32 KiB"}
            }
        }

    companion object {
        fun parse(raw:String):ToolchainScheme {
            val root=schemeDocument(raw)
            root.fields(setOf("scheme","id","name","engine","steps","outputs"),setOf("ui"))
            require(root.get("scheme")==schemeFormat){"不支持的工具链 Scheme 版本"}
            val id=root.text("id",40)
            require(id.matches(Regex("[a-z][a-z0-9-]{0,39}"))){"ID 只能使用小写字母、数字和短横线"}
            val name=root.text("name",64)
            val engine=SchemeEngine.entries.singleOrNull {it.wire==root.get("engine")} ?: error("不支持的执行引擎")
            val array=root.getJSONArray("steps")
            require(array.length() in (if(engine==SchemeEngine.Android)0..0 else 1..16)){"步骤数量不符合引擎要求"}
            val steps=(0 until array.length()).map {index->
                val step=array.getJSONObject(index)
                step.fields(setOf("name","args"))
                val args=step.getJSONArray("args").strings(32,1024)
                require(args.isNotEmpty() && args.first().isNotBlank()){"步骤缺少入口或程序"}
                if(engine==SchemeEngine.Python){
                    require(args.size==1 && args.first().endsWith(".py")){"MicroPython 步骤需要一个 .py 入口文件"}
                    schemePath(args.first())
                }
                SchemeStep(step.text("name",64),args)
            }
            val outputs=root.getJSONArray("outputs").strings(16,256)
            require(outputs.distinct().size==outputs.size && (engine==SchemeEngine.Termux || outputs.isEmpty())){"此引擎不支持这些产物声明"}
            outputs.forEach(::schemePath)
            require(outputs.none {p->outputs.any {other->p.startsWith(other+"/")}}){"产物路径存在文件和目录冲突"}
            val scheme=ToolchainScheme(id,name,engine,steps,outputs)
            if(!root.has("ui"))return scheme
            require(engine!=SchemeEngine.Android){"内置 Android 构建面板不能被替换"}
            return scheme.copy(ui=scheme.parseUi(root.getJSONObject("ui")))
        }
    }
}
internal fun JSONObject.fields(required:Set<String>,optional:Set<String> = emptySet()) {
    val actual=keys().asSequence().toSet()
    require(actual.containsAll(required)){"缺少字段 "+(required-actual).joinToString()}
    require((actual-required-optional).isEmpty()){"不支持的字段 "+(actual-required-optional).joinToString()}
}
internal fun JSONObject.text(key:String,max:Int):String {
    val value=get(key)
    require(value is String && value.isNotBlank() && value.length<=max && value.none(Char::isISOControl)){"无效字段 "+key}
    return value
}
private fun JSONArray.strings(count:Int,length:Int):List<String> {
    require(length()<=count){"列表超过 "+count+" 项"}
    return (0 until length()).map { i->
        val arg=get(i)
        require(arg is String && arg.length<=length && arg.none(Char::isISOControl)){"参数必须是单行字符串"}
        arg
    }
}
internal fun schemePath(path:String) {
    require(path.length in 1..256 && '\\' !in path && path.none(Char::isISOControl) &&
        path.split('/').none {it.isBlank() || it=="." || it==".." || it.equals(".git",true)}){"需要项目内相对文件路径："+path}
}
// A picker state, never an executable or a valid user scheme id.
internal const val unboundScheme=":none"
internal const val unboundTitle="按需选择"
internal val builtinSchemes=listOf(
    ToolchainScheme("android","Android",SchemeEngine.Android,emptyList()),
    ToolchainScheme("python","Python 脚本",SchemeEngine.Python,listOf(SchemeStep("运行脚本",listOf("main.py")))),
    ToolchainScheme("node","Node.js",SchemeEngine.Termux,listOf(SchemeStep("安装锁定依赖",listOf("npm","ci")),
        SchemeStep("构建",listOf("npm","run","build")))),
    ToolchainScheme("rust","Rust / Cargo",SchemeEngine.Termux,listOf(SchemeStep("测试",listOf("cargo","test")),
        SchemeStep("构建 Release",listOf("cargo","build","--release"))))
)
internal fun schemeQuote(s:String)="'"+s.replace("'","'\"'\"'")+"'"
internal fun SchemeStep.command()=args.joinToString(" "){if(it.matches(Regex("[a-zA-Z0-9_./:+@=-]+")))it else schemeQuote(it)}

internal fun schemeDocument(raw:String):JSONObject {
    require(raw.toByteArray().size<=32768){"方案超过 32 KiB"}
    var depth=0
    var quoted=false
    var escaped=false
    for(c in raw){
        if(quoted){
            if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false
        }else when(c){
            '"'->quoted=true
            '{','['->{depth++;require(depth<=9){"方案嵌套过深"}}
            '}',']'->{depth--;require(depth>=0){"JSON 括号不匹配"}}
            '/','#'->error("JSON 不支持注释")
            '\''->error("JSON 字符串需要双引号")
        }
    }
    val parser=org.json.JSONTokener(raw)
    val root=parser.nextValue() as? JSONObject ?: error("方案必须为 JSON 对象")
    require(parser.nextClean()=='\u0000'){"方案包含多余内容"}
    return root
}

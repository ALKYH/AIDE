package com.alky.aide

import org.json.JSONObject
import org.json.JSONTokener
import org.json.JSONException

/** The native endpoint can return several calls at once. Reject a malformed
 * envelope before executing any part of it, without echoing raw arguments. */
internal class InvalidToolBatch(reason:String):IllegalArgumentException(reason)

internal fun nativeToolArguments(message:JSONObject):List<JSONObject>? {
    if(message.isNull("tool_calls"))return null
    val calls=message.optJSONArray("tool_calls") ?: throw InvalidToolBatch("tool_calls 必须为数组")
    val ids=HashSet<String>()
    return List(calls.length()){index->
        fun invalid(issue:String):Nothing=throw InvalidToolBatch("第 ${index+1} 个工具调用$issue")
        val call=calls.optJSONObject(index) ?: invalid("格式错误")
        val id=call.opt("id") as? String
        if(id.isNullOrBlank() || !ids.add(id))invalid("的 id 为空或重复")
        val fn=call.optJSONObject("function") ?: invalid("没有 function")
        val name=fn.opt("name") as? String
        if(name.isNullOrBlank())invalid("缺少工具名")
        if(name==createFlowTool && calls.length()!=1)invalid("需要单独创建工作流")
        if(name==publishSchemeTool && calls.length()!=1)invalid("需要单独发布方案")
        val raw=fn.opt("arguments") as? String ?: invalid("的 arguments 必须为 JSON 对象字符串")
        val args=try {
            val tokens=JSONTokener(raw)
            val value=tokens.nextValue()
            if(value !is JSONObject || tokens.nextClean()!='\u0000' || '\u0000' in raw)invalid("的参数必须是单个 JSON 对象")
            value
        } catch(_:JSONException){invalid("的参数不是完整 JSON 对象")}
        if(name=="write_file" || name=="replace_at"){
            try {validateEdit(name,args)}catch(e:IllegalArgumentException){invalid("无效，"+e.message)}
        }
        args
    }
}

private fun coordinate(args:JSONObject,key:String):Int {
    val raw=args.opt(key)
    val number=when(raw){
        is Int->raw
        is Long,is String->raw.toString().toIntOrNull()
        else->null
    }
    require(number!=null && number>=0){"行号与列号必须为非负整数"}
    return number
}

internal fun validateEdit(name:String,args:JSONObject){
    require((args.opt("path") as? String)?.isNotBlank()==true){"缺少文件路径"}
    if(name=="write_file"){
        require(args.opt("content") is String){"write_file 需要字符串 content，不能缺省或为 null"}
    }else{
        require(name=="replace_at")
        require((args.opt("before") as? String)?.isNotEmpty()==true && args.opt("after") is String){
            "replace_at 需要非空原文 before 和字符串 after"
        }
        val line=coordinate(args,"line")
        val column=coordinate(args,"column")
        require((line==0)==(column==0)){"原文定位请同时将 line 和 column 设为 0"}
    }
}

internal data class SourceReplacement(val text:String,val line:Int,val column:Int)

internal fun sourceReplacement(source:String,args:JSONObject):SourceReplacement {
    validateEdit("replace_at",args)
    val before=args.getString("before")
    val after=args.getString("after")
    val line=coordinate(args,"line")
    val column=coordinate(args,"column")
    if(line!=0)return SourceReplacement(replaceAt(source,line,column,before,after),line,column)
    // Only explicit (0,0) requests use a text anchor. Never silently move a
    // positional edit. Count overlapping matches too, even across newlines.
    require(before.isNotBlank()){"原文定位需要包含非空白字符的片段"}
    val offset=source.indexOf(before)
    require(offset>=0){"未找到完全相同的原文，请重新读取文件"}
    require(source.indexOf(before,offset+1)<0){"原文在文件中有多处匹配，请扩展原文或指定准确行列"}
    var row=1
    var start=0
    for(i in 0 until offset)if(source[i]=='\n'){row++;start=i+1}
    return SourceReplacement(source.replaceRange(offset,offset+before.length,after),row,offset-start+1)
}

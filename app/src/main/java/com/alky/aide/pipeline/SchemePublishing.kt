package com.alky.aide

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal const val publishSchemeTool="publish_toolchain_scheme"
internal const val newSchemeGuide="+"
internal const val publishSchemeDescription="""Publish and select a project-local AIDE toolchain only on user request. Never runs it. Call alone after clarifying requirements with aide_ask_user. spec is one JSON string, e.g. {"scheme":"aide://schemas/toolchain/v1","id":"demo","name":"Demo","engine":"termux","steps":[{"name":"Test","args":["npm","test"]}],"outputs":[],"ui":{"cards":[{"title":"Demo","items":[{"type":"actions","buttons":[{"title":"Run","action":"run","style":"primary","icon":"play"}]}]}]}}. Use a new id and name. In panel redesign mode spec must contain only ui. Never repeat after refusal or success."""

internal fun schemeCatalog(raw:String):List<ToolchainScheme>{
    val list=JSONArray(raw)
    return builtinSchemes+(0 until list.length()).map {ToolchainScheme.parse(list.getString(it))}
}

internal fun ToolchainScheme.editableCopy()=if(this in builtinSchemes)
    copy(id="my-"+id,name="我的 "+name) else this

internal fun schemeProposal(args:JSONObject,base:ToolchainScheme?):ToolchainScheme {
    args.fields(setOf("spec"))
    val spec=args.get("spec")
    require(spec is String || spec is JSONObject){"spec 需要完整的方案 JSON"}
    val raw=spec.toString()
    val proposal=if(base==null)ToolchainScheme.parse(raw) else {
        require(base.engine!=SchemeEngine.Android){"内置 Android 面板不能替换"}
        val response=schemeDocument(raw)
        response.fields(setOf("ui"))
        val source=JSONObject(base.editableCopy().json())
        ToolchainScheme.parse(source.put("ui",response.getJSONObject("ui")).toString())
    }
    require(proposal.ui!=null){"请提供 ui.cards 面板和主运行按钮"}
    return proposal
}

internal data class SchemePublication(val scheme:ToolchainScheme,val before:String,val after:String,
    val resetOptions:Boolean,val replacing:Boolean){
    fun preview()=buildString {
        appendLine((if(replacing)"更新面板" else "新增方案")+" · "+scheme.name+" · "+scheme.engine.title)
        appendLine("方案 ID  "+scheme.id)
        scheme.steps.forEachIndexed {index,step->
            appendLine("\n${index+1}. "+step.title)
            appendLine(step.args.joinToString(" "){JSONObject.quote(it)})
        }
        if(scheme.outputs.isNotEmpty())appendLine("\n产物\n"+scheme.outputs.joinToString("\n"))
    }.trimEnd()

    // Called on the main thread. Compare again after approval, then switch the
    // project selection and close this thread's guide in the same preference edit.
    fun save(prefs:SharedPreferences,guideKey:String?=null,guide:String=""){
        check(prefs.getString("scheme.job","").isNullOrEmpty() && prefs.getString("repoState","")!="running" &&
            prefs.getString("chatBuildState","")!="building"){"构建期间无法发布方案"}
        check(prefs.getString("scheme.catalog","[]")==before){"方案列表已变化，请重新确认"}
        if(guideKey!=null)check(prefs.getString(guideKey,"")==guide){"对话引导已变化，请重新确认"}
        prefs.edit().putString("scheme.catalog",after).putString("scheme.selection",scheme.id).apply {
            if(resetOptions)remove(scheme.optionsKey)
            if(guideKey!=null)remove(guideKey)
        }.apply()
    }
}

internal fun preparePublication(raw:String,scheme:ToolchainScheme,original:String="",base:ToolchainScheme?=null):SchemePublication {
    val schemes=schemeCatalog(raw)
    require(scheme.engine!=SchemeEngine.Android && builtinSchemes.none {it.id==scheme.id}){"请为自定义方案使用独立 ID 和引擎"}
    val previous=schemes.drop(builtinSchemes.size).firstOrNull {it.id==original}
    require(original.isEmpty() || (previous!=null && original==scheme.id)){"原方案不存在或 ID 已改变"}
    if(base!=null)require((base in builtinSchemes || previous==base) && scheme.copy(ui=base.ui)==base.editableCopy()){
        "原方案已变化，请从「工作流 → 构建」重新设计面板"
    }
    require(schemes.none {it.id!=original && (it.id==scheme.id || it.name==scheme.name)}){"方案 ID 或名称已存在"}
    val custom=schemes.drop(builtinSchemes.size).filter {it.id!=original}+scheme
    require(custom.size<=24){"每个项目最多保存 24 个自定义方案"}
    return SchemePublication(scheme,raw,JSONArray(custom.map {it.json()}).toString(),
        previous?.steps!=scheme.steps || previous.ui?.controls!=scheme.ui?.controls,previous!=null)
}

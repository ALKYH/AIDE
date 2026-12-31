package com.alky.aide

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val legacyFamiliesKey="agent.toolFamilies.v1"
internal const val toolProtocolVersion="families-2"
internal fun SharedPreferences.legacyFamilies()=getString(legacyFamiliesKey,"").orEmpty()

internal data class ActionSpec(
    val action:String, val legacyId:String, val operation:String?=null,
    val selector:String?=null, val value:String?=null, val hint:String=""
) {
    val contract get()=ToolRegistry.catalog.getValue(legacyId).parameters
    fun fields():List<String>{
        val names=contract.getJSONArray("required")
        return List(names.length()){names.getString(it)}.filterNot {it=="action" && operation!=null}
    }
    val label get()=action+(if(selector==null)"" else " $selector=$value")
}

internal data class ToolFamily(val name:String,val branches:List<ActionSpec>){
    val ids=branches.map {it.legacyId}.toSet()
    val single=branches.singleOrNull()?.action==""
}

internal class ResolvedCall(val legacyId:String,val args:JSONObject,val callId:String,
    val wireName:String,val action:String,val schemaVersion:Int)

internal object ToolFamilies {
    private fun a(action:String,id:String,operation:String?=null,hint:String="")=
        ActionSpec(action,id,operation,hint=hint)
    private fun family(name:String,vararg actions:ActionSpec)=ToolFamily(name,actions.toList())
    val all=listOf(
        family("filesystem",
            a("list","list_files"),a("list_root","list_root",hint="authorized Android directory names only"),
            a("read","read_file",hint="workspace text"),a("read_lines","read_lines",hint="1-based, count 1-200"),
            a("search","search_source",hint="literal"),a("write","write_file",hint="create or replace text"),
            a("replace","replace_at",hint="exact; line and column 0 for unique match"),
            a("preview",previewFileTool,hint="requested static HTML or Android layout")),
        family("media",a("inspect","inspect_asset",hint="Office/PDF/image/video"),
            a("create","create_document",hint="new DOCX/PDF or tab-separated XLSX, layout single for one-page PDF else empty"),a("transform","transform_media",hint="new JPEG/PNG/WebP, edge 1-4096, quality 1-100, position PDF page or video ms, MP4 startMs-endMs; empty for defaults")),
        family("python",a("execute",pythonTool,hint="isolated Python, print results, fresh interpreter, no network or shell, cwd /work for authorized files, /input for attachments"),
            a("list",listPythonTools),a("register",registerPythonTool,"create","project tool defining run(args), no project data during test"),
            a("update",registerPythonTool,"update"),a("delete",registerPythonTool,"delete","empty description/source/sample"),
            a("call",callPythonTool,hint="enabled tool only")),
        family("shell",a("execute","terminal_command",hint="app Bash, no su"),
            a("packages",termuxPackagesTool,hint=TermuxPackages.description)),
        family("git",a("status","git_status"),a("diff","git_diff",hint="one file, read only")),
        family("build",ActionSpec("compile","build_apk",selector="engine",value="lightweight"),
            ActionSpec("compile","gradle_build",selector="engine",value="gradle"),
            a("publish_scheme",publishSchemeTool),a("inspect","inspect_release"),
            a("test","run_project_tests"),a("test_results","read_test_results")),
        family("artifact",a("list","list_artifacts"),a("inspect",inspectApkTool,hint="owned APK, empty path for current"),
            a("install","install_apk",hint="current lightweight APK only")),
        family("sandbox",a("open","sandbox_open"),a("close","sandbox_close"),a("build","sandbox_build"),
            ActionSpec("observe","sandbox_inspect",selector="output",value="tree"),
            ActionSpec("observe","sandbox_frame",selector="output",value="frame"),
            a("tap","sandbox_tap",hint="480x800"),a("type","sandbox_type"),a("swipe","sandbox_swipe",hint="480x800"),
            a("back","sandbox_back")),
        family(phoneTool,a("",phoneTool)),
        family("knowledge",a("skill_read",readSkillTool),a("skill_create",manageSkillTool,"create"),
            a("skill_update",manageSkillTool,"update"),a("skill_delete",manageSkillTool,"delete","empty description/body"),
            a("remember",memoryTool,"remember","user-confirmed preferences only, no secrets"),
            a("update_memory",memoryTool,"update"),a("forget",memoryTool,"forget","empty text")),
        family(createFlowTool,a("",createFlowTool)),
        family("interaction",a("ask",askUserTool,hint="decision only, never authorization"),
            a("plan",planTool,hint="at most one in_progress step"),a("checkpoint",goalCheckpointTool,hint="goal evidence"))
    )
    val byId=all.flatMap {family->family.ids.map {it to family}}.toMap()
    val byName=all.associateBy {it.name}
    val solo=setOf(phoneTool,createFlowTool,publishSchemeTool)
}

private fun ActionSpec.properties(codex:Boolean):JSONObject =
    (if(legacyId==planTool && codex)interactionDefinition(codexPlanTool).getJSONObject("parameters") else contract)
        .getJSONObject("properties")

// Immutable per-turn projection. Membership always means a legacy permission;
// only definitions() and acceptsWire() expose model function names.
internal class ProjectedTools(
    allowed:Set<String>,val codex:Boolean=false,legacy:String="",val interactions:Boolean=false,denied:String=""
):AbstractSet<String>(){
    private val ids=allowed.filterTo(linkedSetOf()){ToolRegistry.enabled(it,denied)}
    override val size get()=ids.size
    override fun iterator()=ids.iterator()
    override fun contains(element:String)=element in ids
    private val available=if(codex && interactions)ids+nativeChatTools.filter {ToolRegistry.enabled(it,denied)} else ids
    private val fallback=legacy.split(',').toSet()
    private val branches=ToolFamilies.all.associateWith {family->family.branches.filter {it.legacyId in available}}
        .filterValues {it.isNotEmpty()}
    private fun grouped(f:ToolFamily)=!f.single && "*" !in fallback && f.name !in fallback
    private val wireNames=branches.flatMap { (family,actions)->
        if(grouped(family))listOf(family.name) else actions.map {wireLegacy(it.legacyId)}
    }.toSet()
    fun acceptsWire(name:String)=name in wireNames ||
        (if(name==codexPlanTool && codex)planTool else name) in available
    private fun wireLegacy(name:String)=if(name==planTool && codex)codexPlanTool else name
    private val names by lazy {
        buildMap {
            for((family,actions) in branches)if(grouped(family)){
                for((id,options) in actions.groupBy {it.legacyId}){
                    val ref=family.name+"("+options.joinToString("|"){it.label}+")"
                    put(id,ref)
                    if(id==planTool)put(codexPlanTool,ref)
                }
            }
        }
    }
    fun instructions(text:String)=if(names.isEmpty())text else
        word.replace(text){names[it.value] ?: it.value}

    private fun definition(family:ToolFamily,actions:List<ActionSpec>):JSONObject {
        val props=JSONObject().put("action",enumProperty(actions.map {it.action}))
        val guide=actions.joinToString("; "){branch->
            val source=branch.properties(codex)
            val fields=branch.fields()
            branch.selector?.let {key->props.put(key,enumProperty(actions.filter {it.selector==key}.map {it.value!!}))}
            for(field in fields)if(!props.has(field))props.put(field,source.getJSONObject(field))
            val hint=when(branch.legacyId){
                publishSchemeTool->publishSchemeDescription
                planTool->if(codex)"at most one inProgress step" else branch.hint
                else->branch.hint
            }
            branch.label+fields.joinToString(",","(",")")+if(hint.isEmpty())"" else " $hint"
        }
        if(props.has("operation"))props.put("operation",enumProperty(listOf("check","install")))
        val required=actions.map {it.fields().toSet()+listOfNotNull(it.selector)}.reduce {a,b->a intersect b}
        val params=JSONObject().put("type","object").put("properties",props)
            .put("required",JSONArray(listOf("action")+required)).put("additionalProperties",false)
        return JSONObject().put("type","function").put("function",JSONObject()
            .put("name",family.name).put("description","Send action and exactly its listed fields. $guide")
            .put("parameters",params))
    }
    private fun encode()=JSONArray().apply {
        for((family,actions) in branches){
            if(grouped(family))put(definition(family,actions))
            else for(id in actions.map {it.legacyId}.distinct()){
                if(codex && id==planTool)put(JSONObject().put("type","function").put("function",interactionDefinition(codexPlanTool)))
                else put(ToolRegistry.catalog.getValue(id).definition)
            }
        }
    }.toString()

    private val key=listOf(toolProtocolVersion,codex,interactions,available.sorted(),fallback.sorted()).joinToString("/")
    fun definitions():JSONArray{
        val encoded=synchronized(cache){cache[key]} ?: encode().also {synchronized(cache){cache[key]=it}}
        return JSONArray(encoded)
    }
    // For strict Chat Completions endpoints use one closed object per legacy
    // operation. Optional fields from other actions must never be invented.
    fun strictDefinitions():JSONArray {
        require(!codex)
        val definitions=ProjectedTools(ids,legacy="*").definitions()
        for(i in 0 until definitions.length()){
            val fn=definitions.getJSONObject(i).getJSONObject("function")
            fn.getJSONObject("parameters").put("additionalProperties",false)
            fn.put("strict",true)
        }
        return definitions
    }

    companion object {
        private fun validatePythonInput(text:String){
            require(text.toByteArray().size<=12*1024 && '\u0000' !in text)
            val tokens=JSONTokener(text)
            require(tokens.nextValue() is JSONObject && tokens.nextClean()=='\u0000')
        }
        private val word=Regex("[A-Za-z_][A-Za-z_0-9]*")
        private fun enumProperty(values:List<String>)=JSONObject().put("type","string").put("enum",JSONArray(values.distinct()))
        private val cache=object:LinkedHashMap<String,String>(16,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,String>)=size>32
        }
    }
    fun resolve(wire:String,raw:JSONObject,id:String):ResolvedCall {
        fun invalid(reason:String):Nothing=throw InvalidToolBatch(reason)
        if(id.isBlank() || !acceptsWire(wire))invalid("未知或不可用的工具")
        val family=ToolFamilies.byName[wire]
        val grouped=family!=null && grouped(family)
        val args=JSONObject().apply {raw.keys().forEach {put(it,raw.get(it))}}
        val action=if(grouped)args.remove("action") as? String ?: invalid("缺少 action") else ""
        val spec=if(grouped){
            branches.getValue(checkNotNull(family)).singleOrNull {
                it.action==action && (it.selector==null || it.value==args.opt(it.selector))
            } ?: invalid("操作或分支未授权")
        }else null
        if(spec!=null){
            spec.selector?.let {args.remove(it)}
            spec.operation?.let {args.put("action",it)}
        }
        val legacy=spec?.legacyId ?: if(codex && wire==codexPlanTool)planTool else wire
        if(legacy !in available)invalid("工具不在当前范围")
        val name=wireLegacy(legacy)
        val contract=if(name==codexPlanTool)interactionDefinition(name).getJSONObject("parameters")
            else ToolRegistry.catalog[legacy]?.parameters ?: invalid("工具未注册")
        val properties=contract.getJSONObject("properties")
        val required=contract.getJSONArray("required")
        for(i in 0 until required.length())if(!args.has(required.getString(i)))invalid("缺少必填参数")
        for(field in args.keys()){
            val rule=properties.optJSONObject(field) ?: invalid("存在多余参数")
            val value=args.opt(field)
            val numeric=field in setOf("line","column","start","count","x","y","endX","endY")
            if(rule.optString("type")=="string" && value !is String &&
                !(numeric && (value is Int || value is Long)))invalid("参数类型错误")
            if(rule.optString("type")=="array" && value !is JSONArray)invalid("参数必须为数组")
            val options=rule.optJSONArray("enum")
            if(options!=null && (0 until options.length()).none {options.get(it)==value})invalid("参数取值无效")
        }
        fun int(field:String)=args.optString(field).toIntOrNull() ?: invalid("需要整数参数")
        try {
            when(legacy){
                "read_lines"->require(int("start")>0 && int("count") in 1..200)
                "write_file","replace_at"->validateEdit(legacy,args)
                "sandbox_tap","sandbox_swipe"->{
                    require(int("x") in 0..479 && int("y") in 0..799)
                    if(legacy=="sandbox_swipe")require(int("endX") in 0..479 && int("endY") in 0..799)
                }
                termuxPackagesTool->{
                    require(args.getString("operation") in setOf("check","install"))
                    TermuxPackages.parse(args)
                }
                registerPythonTool->{
                    if(args.getString("action")=="delete"){
                        require(listOf("description","source","sample").all {args.getString(it).isEmpty()})
                    }else {
                        val tool=PythonAction.parse(args)
                        validatePythonInput(tool.sample)
                    }
                }
                callPythonTool->validatePythonInput(args.getString("input"))
                manageSkillTool->{
                    if(args.getString("action")=="delete"){
                        require(args.getString("body").isEmpty() && args.getString("description").isEmpty())
                    }else validateSkills(listOf(UserSkill(args.getString("name"),args.getString("description"),args.getString("body"))))
                }
                memoryTool->{
                    val text=args.getString("text")
                    if(args.getString("action")=="forget")require(text.isEmpty())
                    else validateMemories(listOf(MemoryNote(args.getString("key"),text)))
                }
                goalCheckpointTool->{
                    require(args.getString("progress").isNotBlank() && args.getString("progress").length<=1000)
                    val next=args.getString("next")
                    require(next.length<=500 && (args.getString("status")!="active" || next.isNotBlank()))
                }
                phoneTool->phoneArguments(args)
                planTool->{
                    val steps=args.getJSONArray("plan")
                    taskSteps(steps)
                    val normalized=JSONArray()
                    for(i in 0 until steps.length()){
                        val step=steps.getJSONObject(i)
                        require(step.length()==2 && step.opt("step") is String && step.getString("step").length<=300)
                        val status=when(step.getString("status")){
                            "in_progress","inProgress"->if(codex)"inProgress" else "in_progress"
                            else->step.getString("status")
                        }
                        normalized.put(JSONObject().put("step",step.getString("step")).put("status",status))
                    }
                    args.put("plan",normalized)
                }
                askUserTool->{
                    val choices=args.getJSONArray("options")
                    require(args.getString("question").isNotBlank() && args.getString("question").length<=500)
                    require(choices.length()<=4 && (0 until choices.length()).all {
                        choices.opt(it) is String && choices.getString(it).length in 1..120
                    })
                }
            }
        }catch(_:IllegalArgumentException){invalid("参数不符合操作约束")}
        catch(_:org.json.JSONException){invalid("参数结构无效")}
        return ResolvedCall(name,args,id,wire,action,if(grouped)2 else 1)
    }
}

// Validate the complete response before the first approval or side effect.
// Keep the exact model message in history. Tool receipts use its original ID.
internal class ToolBatchResolver(private val tools:ProjectedTools){
    private val seen=HashSet<String>()
    fun resolve(message:JSONObject):List<ResolvedCall>? {
        val arguments=nativeToolArguments(message) ?: return null
        val calls=message.getJSONArray("tool_calls")
        val resolved=arguments.mapIndexed {index,args->
            val call=calls.getJSONObject(index)
            val id=call.getString("id")
            if(id in seen)throw InvalidToolBatch("重复调用 ID")
            val name=call.getJSONObject("function").getString("name")
            val result=tools.resolve(name,args,id)
            if(result.legacyId==goalCheckpointTool && index!=arguments.lastIndex)
                throw InvalidToolBatch("目标检查点必须放在本批最后")
            if(arguments.size>1 && result.legacyId in ToolFamilies.solo)throw InvalidToolBatch("此操作必须单独调用")
            result
        }
        seen.addAll(resolved.map {it.callId})
        return resolved
    }
}

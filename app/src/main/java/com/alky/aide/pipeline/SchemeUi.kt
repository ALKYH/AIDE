package com.alky.aide

import org.json.JSONArray
import org.json.JSONObject

/** UI documents reference the reviewed steps and artifacts by their one-based positions.
 * No widget can supply a command, file path, URL or Compose class name. */
internal data class SchemeUi(val cards:List<SchemeCard>,val spacing:String="regular"){
    val controls=cards.flatMap {it.items}.filterIsInstance<SchemeControl>()
    fun json()=JSONObject().put("cards",JSONArray(cards.map {it.json()}))
        .apply {if(spacing!="regular")put("spacing",spacing)}
}
internal data class SchemeCard(val title:String,val items:List<SchemeItem>,val style:String="group"){
    fun json()=JSONObject().put("title",title).put("items",JSONArray(items.map {it.json()}))
        .apply {if(style!="group")put("style",style)}
}
internal sealed interface SchemeItem {fun json():JSONObject}
internal enum class SchemeData(val wire:String):SchemeItem {
    Status("status"),Steps("steps"),Log("log"),Outputs("outputs");
    override fun json()=JSONObject().put("type",wire)
}
internal data class SchemeNote(val title:String,val summary:String,val icon:String?):SchemeItem {
    override fun json()=JSONObject().put("type","info").put("title",title).put("summary",summary).put("icon",icon)
}
internal sealed interface SchemeControl:SchemeItem {
    val refs:List<Int>
    val default:Int
    val key:String get()=refs.first().toString()
    fun selected(values:JSONObject):Int {
        val value=values.opt(key) as? Int ?: return default
        return if(value in refs || this is SchemeToggle && value==0)value else default
    }
}
internal data class SchemeToggle(val title:String,val step:Int,val checked:Boolean):SchemeControl {
    override val refs=listOf(step)
    override val default=if(checked)step else 0
    override fun json()=JSONObject().put("type","toggle").put("title",title).put("step",step).put("checked",checked)
}
internal data class SchemeChoice(val title:String,override val refs:List<Int>,override val default:Int,val style:String):SchemeControl {
    override fun json()=JSONObject().put("type","choice").put("title",title).put("steps",JSONArray(refs))
        .put("selected",default).put("style",style)
}
internal data class SchemeActions(val buttons:List<SchemeButton>,val layout:String="stack"):SchemeItem {
    override fun json()=JSONObject().put("type","actions").put("layout",layout).put("buttons",JSONArray(buttons.map {it.json()}))
}
internal enum class SchemeAction(val wire:String){
    Run("run"),Details("details"),Log("log"),Outputs("outputs"),Reset("reset"),Edit("edit"),Export("export")
}
internal data class SchemeButton(val title:String,val action:SchemeAction,val style:String,val icon:String?,
    val steps:List<Int>?=null,val outputs:List<Int>?=null){
    fun json()=JSONObject().put("title",title).put("action",action.wire).put("style",style).put("icon",icon).apply {
        steps?.let {put("steps",JSONArray(it))}
        outputs?.let {put("outputs",JSONArray(it))}
    }
}

internal val ToolchainScheme.optionsKey get()="scheme.options."+id
internal fun schemeValues(raw:String)=runCatching {JSONObject(raw)}.getOrElse {JSONObject()}

/** A shortcut runs its explicit steps, or follows the selected controls of the current scheme.
 * An explicit subset only collects outputs requested by that shortcut. */
internal fun ToolchainScheme.resolveRun(values:JSONObject,button:SchemeButton?=null):ToolchainScheme {
    require(button==null || button.action==SchemeAction.Run)
    val skipped=mutableSetOf<Int>()
    ui?.controls?.forEach {control->skipped.addAll(control.refs-control.selected(values))}
    val chosen=button?.steps?.map {steps[it-1]} ?: steps.filterIndexed {i,_->i+1 !in skipped}
    val files=button?.outputs?.map {outputs[it-1]} ?: if(button?.steps==null)outputs else emptyList()
    return copy(steps=chosen,outputs=files,ui=null)
}

private val panelIcons=setOf("play","tools","code","settings","file","files","term","refresh","history","info","check",
    "release","save","cloud","book","graph","skill","queue","device","warning","search","tiles","model")
private fun JSONObject.icon()=if(has("icon"))text("icon",16).also {require(it in panelIcons){"未知图标 $it"}} else null
private fun JSONObject.option(key:String,default:String,vararg others:String):String {
    if(!has(key))return default
    return text(key,16).also {require(it==default || it in others){"不支持的 $key 值 $it"}}
}
private fun JSONObject.index(key:String,limit:Int):Int {
    val number=get(key)
    require(number is Int && number in 1..limit){"$key 应为 1 至 $limit 的编号"}
    return number
}
private fun JSONObject.indices(key:String,limit:Int,min:Int=1,max:Int=16):List<Int> {
    val list=getJSONArray(key)
    require(list.length() in min..max){"$key 的数量应为 $min 至 $max"}
    return (0 until list.length()).map {i->
        val number=list.get(i)
        require(number is Int && number in 1..limit){"$key 引用了无效编号 $number"}
        number
    }.also {refs->require(refs.distinct().size==refs.size){"$key 编号不能重复"}}
}
private fun <T> JSONObject.objects(key:String,max:Int,parse:(JSONObject)->T):List<T>{
    val array=getJSONArray(key)
    require(array.length() in 1..max){"$key 需要 1 至 $max 项"}
    return (0 until array.length()).map {index->
        try {parse(array.getJSONObject(index))}
        catch(e:Exception){throw IllegalArgumentException("$key[${index+1}] · "+e.message,e)}
    }
}

internal fun ToolchainScheme.parseUi(doc:JSONObject):SchemeUi {
    doc.fields(setOf("cards"),setOf("spacing"))
    val assigned=mutableSetOf<Int>()
    val data=mutableSetOf<SchemeData>()
    var fullRun=false
    var count=0
    fun button(obj:JSONObject):SchemeButton=with(obj){
        val action=SchemeAction.entries.singleOrNull {it.wire==get("action")} ?: error("未知按钮操作")
        val run=action==SchemeAction.Run
        fields(setOf("title","action"),if(run)setOf("icon","style","steps","outputs") else setOf("icon","style"))
        val subset=if(has("steps"))indices("steps",steps.size) else null
        require(subset==null || subset==subset.sorted()){"请按声明顺序引用步骤"}
        val files=if(has("outputs"))indices("outputs",outputs.size,0) else null
        if(run && subset==null && files==null)fullRun=true
        SchemeButton(text("title",24),action,option("style","secondary","primary","quiet"),icon(),subset,files)
    }
    fun item(obj:JSONObject):SchemeItem=with(obj){
        require(++count<=32){"面板最多 32 个组件"}
        val type=text("type",16)
        val result=when(type){
            "info"->{
                fields(setOf("type","title","summary"),setOf("icon"))
                SchemeNote(text("title",48),text("summary",240),icon())
            }
            "toggle"->{
                fields(setOf("type","title","step"),setOf("checked"))
                val checked=if(has("checked"))get("checked") else true
                require(checked is Boolean){"checked 必须为布尔值"}
                SchemeToggle(text("title",48),index("step",steps.size),checked)
            }
            "choice"->{
                fields(setOf("type","title","steps"),setOf("style","selected"))
                val ids=indices("steps",steps.size,2,6)
                val selected=if(has("selected"))index("selected",steps.size) else ids.first()
                require(selected in ids){"默认步骤不在选项内"}
                require(ids.map {steps[it-1].title}.distinct().size==ids.size){"选项名称不能重复"}
                SchemeChoice(text("title",48),ids,selected,option("style","menu","tabs"))
            }
            "actions"->{
                fields(setOf("type","buttons"),setOf("layout"))
                val layout=option("layout","stack","row")
                SchemeActions(objects("buttons",if(layout=="row")2 else 4,::button),layout)
            }
            else->{
                fields(setOf("type"))
                val block=SchemeData.entries.firstOrNull {it.wire==type} ?: error("未知组件 $type")
                require(data.add(block)){"组件 $type 不可重复"}
                block
            }
        }
        if(result is SchemeControl)require(result.refs.all {assigned.add(it)}){"同一步骤不能绑定多个控件"}
        result
    }
    val cards=doc.objects("cards",8){card->
        card.fields(setOf("title","items"),setOf("style"))
        SchemeCard(card.text("title",48),card.objects("items",8,::item),card.option("style","group","card","fold","accent"))
    }
    require(fullRun){"需保留一个不指定 steps 或 outputs 的 run 按钮"}
    val result=SchemeUi(cards,doc.option("spacing","regular","compact","airy"))
    require(copy(ui=result).resolveRun(JSONObject()).steps.isNotEmpty()){"默认至少启用一个步骤"}
    return result
}

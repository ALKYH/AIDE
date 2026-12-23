package com.alky.aide

import android.text.InputType

/** Local, literal assignments only. Form values and arbitrary hints are never
 * control labels. Saving/submitting is a separate operation, outside this path. */
internal object SkyForm {
    const val hint="Input rows are redacted native fields. Empty fields may be filled only with literal user assignments. Verified means a local exact read-back, not that the form was saved. Never retype occupied or verified fields. "
    private val names=mapOf(
        "Title" to listOf("标题","标题栏","主题","title","subject"),
        "Subtitle" to listOf("副标题","subtitle"),
        "Description" to listOf("描述","说明","description"),
        "Notes" to listOf("备注","附注","笔记","notes","note","memo"),
        "Content" to listOf("内容","正文","文本","body","content","text"),
        "Details" to listOf("详情","详细信息","细节","details","detail"),
        "Summary" to listOf("摘要","概述","summary"),
        "Location" to listOf("地点","位置","场地","location","place","venue"),
        "Category" to listOf("分类","类别","category"),
        "Tags" to listOf("标签","tag","tags"),
        "Label" to listOf("标记","label"),
        "Name" to listOf("名称","name")
    ).flatMap {(key,aliases)->aliases.map {it to key}}.toMap()
    private val descriptive=setOf("Description","Notes","Content","Details")
    private val privateText=Regex("""密码|口令|密钥|授权|验证码|付款|收款|金额|卡号|账号|账户|登录|注册|收件人|地址|手机号|邮箱|联系人|姓名|身份证|网址|搜索|发布|发送|password|passwd|secret|auth|api.?key|token|passcode|pin.?code|one.?time|payment|credit|card|bank|amount|recipient|address|phone|email|mailbox|login|username|user.?name|account|url|search|query|message|comment|(?:^|[^a-z])(?:otp|pin|cvv|iban|key|chat)(?:$|[^a-z])""",RegexOption.IGNORE_CASE)
    private val prefix=Regex("""^(?:请输入|填写|输入|添加|(?:enter|add|type|write) (?:a |an )?)""")
    private val suffix=Regex("""(?:\s*\((?:optional|required|可选|必填)\)|[ .…:：*])+$""")
    private val delimiters=Regex("""[^a-z]+""")
    private val wordStart=Regex("""([a-z])([A-Z])""")
    // Return a constant from a small vocabulary, never node.text or a supplied hint.
    fun label(id:String?,hint:String?,description:String?,inputType:Int):String? {
        // Only plain text. Exclude password, URI, mail, phone and numeric variations.
        val type=inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        if(type!=InputType.TYPE_NULL && type!=InputType.TYPE_CLASS_TEXT)return null
        val resource=id.orEmpty().substringAfterLast('/')
        val labels=listOfNotNull(hint,description).filter {it.isNotBlank()}
        if(privateText.containsMatchIn(resource) || labels.any {it.length>70 || privateText.containsMatchIn(it)})return null
        val inferred=labels.mapNotNull {names[it.trim().lowercase().replaceFirst(prefix,"").replace(suffix,"").trim()]}.distinct()
        if(inferred.isNotEmpty())return inferred.singleOrNull()
        val words=wordStart.replace(resource,"$1 $2").lowercase().split(delimiters)
            .filterNot {it in setOf("input","edit","edittext","text","field","et","view","layout","editor","box","")}
        return words.lastOrNull()?.let {names[it]}
    }
    private val literal=Regex("""「([^「」\n]*)」|“([^“”\n]*)”|"([^"\n]*)"|『([^『』\n]*)』""")
    private val fieldBefore=Regex("""(?<![a-zA-Z0-9_])("""+
        names.keys.sortedByDescending {it.length}.joinToString("|")+
        """)\s*(?:栏|字段)?\s*(?:填写为|填写|填入|输入|设为|写为|写上|写入|为|是|用|is|as|to)?\s*[:=：]?\s*$""",RegexOption.IGNORE_CASE)
    private val intent=Regex("""填入|填写|输入|写入|新建|创建|添加|记录|草稿|起草|撰写|写一|写下|\b(?:create|new|enter|fill|write|draft|add|type)\b""",RegexOption.IGNORE_CASE)
    private val negative=Regex("""不要|别|不许|无需|禁止|不必|不用|不能|如果|否则|如何|怎么|[?？]|\b(?:never|not|don't|unless|if|how)\b""",RegexOption.IGNORE_CASE)
    private val noSubmit=Regex("""(?:不要|不用|无需)(?:提交|保存|发送|发布)|(?:do not|don't) (?:send|submit|save|post)""",RegexOption.IGNORE_CASE)
    private fun assignments(task:String):Map<String,String> {
        if(task.length !in 1..1200)return emptyMap()
        val scope=literal.replace(task," ").replace(noSubmit," ")
        if(!intent.containsMatchIn(scope) || negative.containsMatchIn(scope))return emptyMap()
        val result=mutableMapOf<String,String>()
        var cursor=0
        for(value in literal.findAll(task)){
            val context=task.substring(cursor,value.range.first)
            cursor=value.range.last+1
            val match=fieldBefore.find(context) ?: continue
            val key=names.getValue(match.groupValues[1].lowercase())
            val text=value.value.drop(1).dropLast(1)
            if(key in result || text.isBlank() || privateText.containsMatchIn(text) ||
                runCatching {SkyDeviceRules.validateText(text)}.isFailure)return emptyMap()
            result[key]=text
        }
        return result
    }
    fun state(isEmpty:Boolean,attempted:String?,current:CharSequence?)=when {
        attempted==null->if(isEmpty)"empty" else "occupied"
        !isEmpty && current?.toString()==attempted->"verified"
        else->"unconfirmed"
    }
    private val row=Regex("""Input \[(\d+),(\d+),(\d+),(\d+)] ([A-Za-z]+) \((empty|occupied|verified|unconfirmed)\)( \(focused\))?""")
    private data class Field(val label:String,val state:String,val focused:Boolean,val l:Int,val t:Int,val r:Int,val b:Int){
        fun contains(x:Int,y:Int)=x in l until r && y in t until b
    }
    private fun fields(frame:SkyFrame)=frame.controls.lineSequence().mapNotNull {line->
        val m=row.matchEntire(line)?.groupValues ?: return@mapNotNull null
        if(m[5] !in names.values)return@mapNotNull null
        val (l,t,r,b)=m.slice(1..4).map {it.toIntOrNull() ?: return@mapNotNull null}
        if(l<0 || r>480 || t<0 || b>800 || l>=r || t>=b)return@mapNotNull null
        Field(m[5],m[6],m[7].isNotEmpty(),l,t,r,b)
    }.toList()
    fun verified(frame:SkyFrame)=fields(frame).filter {it.state=="verified"}.map {it.label}
    fun required(task:String)=assignments(task).keys

    // Use local completion only if every part of this request can be proven
    // by reading the fields. Additional dates, switches or research require
    // the regular model review, even if the text fields are complete.
    private val draftWords=Regex("""(?:请|帮我|在|为|用|新建|创建|填写|填入|一条|一份|一个|日程|事件|任务|待办|笔记|便签|文档|草稿|保留|停留|留|页面|不要保存|不要提交|暂不保存|不保存|[，,。.:：、\s])+""")
    fun justDraft(task:String,names:List<String>):Boolean {
        if("草稿" !in task || required(task).isEmpty())return false
        val pieces=StringBuilder()
        var cursor=0
        for(m in literal.findAll(task)){
            val before=task.substring(cursor,m.range.first)
            val field=fieldBefore.find(before) ?: return false
            pieces.append(before.take(field.range.first))
            cursor=m.range.last+1
        }
        val text=pieces.append(task.substring(cursor)).toString()
        val name=names.filter {it.isNotBlank() && text.contains(it,true)}.maxByOrNull {it.length} ?: return false
        return draftWords.matches(text.replaceFirst(name,"",true))
    }
    private fun Field.requested(keys:Set<String>,fields:List<Field>):String? {
        if(fields.count {it.label==label}!=1)return null
        if(label in keys)return label
        if(label in descriptive && fields.count {it.label in descriptive}==1)
            return keys.singleOrNull {it in descriptive}
        return null
    }
    fun pending(task:String,frame:SkyFrame):List<String> {
        val keys=required(task)
        val visible=fields(frame)
        val confirmed=visible.filter {it.state=="verified"}.mapNotNull {it.requested(keys,visible)}
        return keys.filterNot {it in confirmed}
    }
    fun matches(task:String,frame:SkyFrame)=verified(frame).isNotEmpty() && required(task).isNotEmpty() && pending(task,frame).isEmpty()
    fun next(task:String,frame:SkyFrame):SkyAction? {
        if("Input [" !in frame.controls || "\nWeb content\n" in frame.controls || "Focused search field" in frame.controls)return null
        val requested=assignments(task)
        if(requested.isEmpty())return null
        val fields=fields(frame)
        if(fields.count {it.focused}>1 || fields.any {it.state=="unconfirmed"})return null
        for(field in fields.sortedByDescending {it.focused}){
            if(field.state!="empty")continue
            val value=requested[field.requested(requested.keys,fields)] ?: continue
            val x=(field.l+field.r)/2
            val y=(field.t+field.b)/2
            if(x !in 5..474 || y !in 41..752 || fields.count {it.contains(x,y)}!=1 ||
                SkyDeviceRules.restrictedTap(frame.controls,x,y))continue
            if(field.focused)return SkyAction(SkyTool.Type,frame.id,emptyMap(),value)
            return SkyAction(SkyTool.Tap,frame.id,mapOf("x" to x,"y" to y),"")
        }
        return null
    }
    fun allows(task:String,frame:SkyFrame,action:SkyAction):Boolean =
        (action.op==SkyTool.Tap || action.op==SkyTool.Type) && next(task,frame)==action
}

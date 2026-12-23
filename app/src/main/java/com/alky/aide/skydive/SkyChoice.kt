package com.alky.aide

/** Resolve a finite set of user choices, using only the foreground app's native
 * controls. A click is never evidence. Re-check the form after each selection,
 * even if the popup disappeared or the transport had to reconnect. */
internal class SkyChoice(task:String) {
    companion object {
        private val fields=mapOf(
            "Priority" to listOf("优先级","优先程度","priority"),
            "Availability" to listOf("忙闲状态","忙闲","可用性","可用状态","显示为","availability","show as","show me as"),
            "Visibility" to listOf("可见性","可见范围","隐私","visibility","privacy"),
            "Reminder" to listOf("提醒时间","提醒","通知时间","reminder","alert","notification"),
            "Repeat" to listOf("重复频率","重复周期","重复","重复方式","repeat","recurrence","frequency"),
            "Calendar" to listOf("日历","calendar"),
            "Type" to listOf("类型","事件类型","日程类型","type","event type"),
            "Category" to listOf("分类","类别","category"),
            "List" to listOf("清单","列表","list","task list"),
            "Unit" to listOf("单位","计量单位","unit","units"),
            "Color" to listOf("颜色","色彩","color","colour"),
            "Format" to listOf("格式","format"),
            "Sort" to listOf("排序方式","排序","sort","sort by")
        ).flatMap {(key,aliases)->aliases.map {it to key}}.toMap()
        private val bad=Regex("""密码|口令|密钥|登录|收件|账户|账号|付款|支付|价格|订单|实名|银行卡|发送|发布|提交|删除|授权|卸载|购买|保存|公开|共享|邀请|权限|同意|隐身|验证|确认|添加|新建|允许|取消|(?:password|secret|token|payment|account|recipient|private key|email|login|purchase|send|submit|invite|delete|erase|publish|share|allow|grant|public)|\b(?:pin|card|pay|buy|save|accept|cancel|add|new|confirm|post|login|sign in|remove)\b""",RegexOption.IGNORE_CASE)
        private val splitId=Regex("""([a-z])([A-Z])""")
        private val spaces=Regex("""[\s\p{Zs}]+""")
        private val splitWords=Regex("[^a-z]+")
        private fun clean(value:String)=value.trim().lowercase().replace(spaces," ")
        private fun key(value:String)=fields[clean(value).trimEnd(':','：')]
        // Only a constant may leave this metadata resolver, never an arbitrary
        // resource ID, hint or content description.
        fun field(id:String?,hint:String?,description:String?):String? {
            val name=id.orEmpty().substringAfterLast('/')
            val labels=listOfNotNull(hint,description)
            if(bad.containsMatchIn(name) || labels.any {it.length>90 || bad.containsMatchIn(it)})return null
            val guesses=labels.mapNotNull {key(it.substringBefore(':').substringBefore('：'))}.distinct()
            if(guesses.isNotEmpty())return guesses.singleOrNull()
            val words=splitId.replace(name,"$1 $2").lowercase().split(splitWords)
            return words.mapNotNull {fields[it]}.lastOrNull()
        }

        // Translate only within a field. There is no fuzzy option selection.
        private val options=mapOf(
            "Priority" to listOf("high|high priority|高|高优先级","low|low priority|低|低优先级",
                "medium|medium priority|中|中优先级","normal|normal priority|普通|一般","none|no priority|无|无优先级"),
            "Availability" to listOf("busy|忙碌|忙|繁忙","free|available|空闲|闲|有空|可用","tentative|暂定"),
            "Visibility" to listOf("private|私密|私人|仅自己可见","default|默认|calendar default|日历默认"),
            "Reminder" to listOf("no reminder|no reminders|none|不提醒|无提醒","at time of event|at start time|开始时"),
            "Repeat" to listOf("never|none|no repeat|does not repeat|do not repeat|不重复|从不|one-time event|once",
                "daily|every day|每天|每日","weekly|every week|每周","monthly|every month|每月","yearly|every year|每年",
                "every weekday|weekdays|每个工作日|工作日")
        ).mapValues {(_,groups)->groups.flatMap {g->g.split('|').map {it to g}}.toMap()}
        private val minutes=Regex("""(?:提前\s*)?(\d{1,4})\s*(?:分钟前?|minutes? before|mins? before)""")
        private fun option(field:String,text:String):String? {
            val name=clean(text)
            if(field=="Reminder")minutes.matchEntire(name)?.let {return it.groupValues[1]+" min before"}
            return options[field]?.get(name)
        }
        private val literal=Regex("""「[^「」\n]*」|“[^“”\n]*”|"[^"\n]*"|『[^『』\n]*』""")
        private val verb=Regex("""选择|选为|选中|选成|选…|设为|设置|改为|改成|切换|新建|创建|草稿|\b(?:set|select|choose|change|switch|create|draft)\b""",RegexOption.IGNORE_CASE)
        private val denied=Regex("""禁止|不要|别选|不要选|无需|不用|不能|不许|如果|若|除非|怎么|如何|[?？]|\b(?:not|never|don't|unless|if|how)\b""",RegexOption.IGNORE_CASE)
        private val noSubmit=Regex("""(?:不要|不用|无需)(?:提交|保存|发送|发布)|(?:do not|don't) (?:send|submit|save|post)""",RegexOption.IGNORE_CASE)
        private val dropdown=Regex("""(?:下拉(?:菜单|列表|框|选项)?|单选(?:框|项)?|dropdown|drop-down|spinner|radio)(?:中|里)?""")
        private val prefix="""(?<![a-z0-9_])("""+fields.keys.sortedByDescending {it.length}.joinToString("|")+
            """)\s*(?:栏|字段|选项)?\s*"""
        private const val set="""设置为|设置成|选择为|选择|选中|设为|改为|改成|切换到|选为|选成|选|为|是|用|\b(?:is|as|to)\b"""
        private val assign=Regex(prefix+"(?:"+set+""")?\s*[:=：]?\s*$""")
        private val special=Regex("""选择|选中|选为|选|choose|select|dropdown|下拉|单选""")
        private val simple=Regex(prefix+"(?:"+set+"""|[:=：])\s*([^。；，、,;.\n]{1,40})(?=[。；，、,;.\n]|$)""")
        private fun parse(task:String):List<Request>{
            if(task.length !in 1..1200)return emptyList()
            val scope=literal.replace(task,"…").lowercase().replace(noSubmit," ")
            if(!verb.containsMatchIn(scope) || denied.containsMatchIn(scope))return emptyList()
            val result=mutableMapOf<String,String>()
            fun add(field:String,value:String):Boolean {
                val text=clean(value)
                if(value.length !in 1..64 || text.isEmpty() || value.any {it.isISOControl()} || "[input]" in text ||
                    sensitiveLabel.containsMatchIn(text) || bad.containsMatchIn(text) || field in result ||
                    text in setOf("ok","done","确定","完成","yes","同意","是") ||
                    field=="Visibility" && option(field,text)==null)return false
                result[field]=text
                return true
            }
            var last=0
            for(m in literal.findAll(task)){
                val before=task.substring(last,m.range.first).lowercase()
                last=m.range.last+1
                val value=m.value.drop(1).dropLast(1)
                val field=key(value)
                if(field!=null && dropdown.matchAt(task.substring(last).trimStart().lowercase(),0)!=null){
                    last=m.range.first
                    continue
                }
                val match=assign.find(before.replace(dropdown," ").replace(literal){it.value.drop(1).dropLast(1)}) ?: continue
                val name=fields.getValue(match.groupValues[1])
                if(name in setOf("Category","List","Calendar") && !special.containsMatchIn(before))continue
                if(!add(name,value))return emptyList()
            }
            for(m in simple.findAll(scope.replace(dropdown," "))){
                val name=fields.getValue(m.groupValues[1])
                val value=m.groupValues[2]
                if(option(name,value)!=null && !add(name,value))return emptyList()
            }
            return result.map {(name,value)->Request(name,value)}
        }
        private val row=Regex("""(button|view|Input|Spinner|Radio|tab|link) \[(\d+),(\d+),(\d+),(\d+)](?: (.*))?""")
        private val state=Regex(""" \((checked|unchecked|partial)\)$""")
    }
    private data class Request(val field:String,val value:String){
        private val alias=option(field,value)
        fun accepts(text:String)=text==value || alias!=null && option(field,text)==alias
        fun named(text:String)=key(text)==field
        fun content(text:String):String? {
            if(named(text))return ""
            for((prefix,name) in fields)if(name==field && text.startsWith(prefix) &&
                text.getOrNull(prefix.length) in listOf(' ',':','：',',','，','=')){
                return text.drop(prefix.length).trimStart(' ',':','：',',','，','=')
            }
            return null
        }
    }
    private data class Row(val role:String,val l:Int,val t:Int,val r:Int,val b:Int,val label:String,val check:String?){
        val x get()=(l+r)/2
        val y get()=(t+b)/2
        fun covers(other:Row)=other.x in l until r && other.y in t until b
        fun beside(other:Row)=other.r<=l+8 && other.y in t-4..b+4 && l-other.r<=200
        val target get()=role=="button" && b-t in 10..122
    }
    private class Page(val frame:SkyFrame){
        val pkg=frame.controls.substringBefore('\n').removePrefix("Foreground package: ")
        val popup=frame.controls.lineSequence().any {it=="Popup"}
        val rows=frame.controls.lineSequence().mapNotNull {line->
            val m=row.matchEntire(line)?.groupValues ?: return@mapNotNull null
            val (l,t,r,b)=m.slice(2..5).map {it.toIntOrNull() ?: return@mapNotNull null}
            if(l<0 || r>480 || t<0 || b>800 || l>=r || t>=b)return@mapNotNull null
            val label=m[6].trim().lowercase()
            Row(m[1],l,t,r,b,clean(label.replace(state,"")),state.find(label)?.groupValues?.get(1))
        }.toList()
        // A native PopupWindow can expose CheckedTextView children as view
        // rather than button. Treat only checkable rows in this popup as
        // candidates, never an arbitrary label on the underlying form.
        private fun choiceView(row:Row)=popup && row.role=="view" &&
            row.check in setOf("checked","unchecked") && row.b-row.t in 10..122 &&
            rows.none {it.target && it.covers(row)}
        val buttons=rows.filter {it.target || choiceView(it)}
        fun texts(button:Row)=rows.filter {it==button || it.role=="view" && button.covers(it)}
        fun radio(button:Row)=rows.any {it.role=="Radio" && button.covers(it)}
        fun accepts(button:Row,request:Request)=texts(button).any {request.accepts(it.label)}
        fun checked(button:Row)=texts(button).any {it.check=="checked"}
        fun tap(hit:Row):SkyAction? {
            if(hit !in buttons || hit.x !in 5..474 || hit.y !in 41..752 ||
                rows.lastOrNull {it.covers(hit) && (it.role in setOf("button","tab","link") || it==hit)}!=hit ||
                rows.any {it.covers(hit) && (it.role=="Input" || it.label=="[input]" || it.check=="partial" ||
                    bad.containsMatchIn(it.label) || sensitiveLabel.containsMatchIn(it.label))} ||
                texts(hit).any {bad.containsMatchIn(it.label)} ||
                SkyDeviceRules.restrictedTap(frame.controls,hit.x,hit.y))return null
            return SkyAction(SkyTool.Tap,frame.id,mapOf("x" to hit.x,"y" to hit.y),"")
        }
        fun host(request:Request):Row? {
            val candidates=buttons.filter {button->
                if(radio(button) || button.check!=null)return@filter false
                val spinners=rows.filter {it.role=="Spinner" && button.covers(it)}
                if(spinners.size>1 || spinners.any {it.label.isNotBlank() && !request.named(it.label)})return@filter false
                val labels=texts(button)
                labels.any {entry->request.content(entry.label)?.let {it.isEmpty() || spinners.isNotEmpty() ||
                    option(request.field,it)!=null || request.accepts(it) || ':' in entry.label || '：' in entry.label}==true} ||
                    spinners.any {request.named(it.label)} ||
                    rows.any {it.role=="view" && request.named(it.label) && button.beside(it)} &&
                        (spinners.isNotEmpty() || labels.any {option(request.field,it.label)!=null})
            }
            if(candidates.isNotEmpty())return candidates.singleOrNull()
            // Compact form rows frequently show only their current enum value.
            if(rows.none {it.role=="Input" || it.role=="Spinner"})return null
            return buttons.singleOrNull {button->
                button.check==null && !radio(button) && texts(button).any {option(request.field,it.label)!=null} &&
                    rows.none {it.role=="Spinner" && button.covers(it) && it.label.isNotEmpty() && !request.named(it.label)}
            }
        }
        fun inline(request:Request):Row? {
            val group=buttons.filter {radio(it)}
            if(group.size<2 || rows.none {request.named(it.label) && it.role=="view"})return null
            return group.singleOrNull {accepts(it,request)}
        }
        fun fulfilled(request:Request):Boolean {
            val button=host(request) ?: return inline(request)?.let {checked(it)}==true
            return texts(button).any {request.accepts(request.content(it.label) ?: it.label)}
        }
    }
    private enum class Step { Open, Choose, Confirm }
    private data class Pending(val key:Request,val pkg:String,val step:Step,val action:SkyAction)
    private val requests=parse(task)
    private var proposed:Pending?=null
    private var active:Pending?=null
    val required get()=requests.isNotEmpty()
    val summary get()=requests.joinToString("、"){it.field+"="+it.value}
    val pending get()=active!=null
    fun sent(action:SkyAction){
        proposed?.takeIf {it.action==action}?.let {active=it}
        proposed=null
    }
    private fun page(frame:SkyFrame):Page? {
        if(!required || !frame.controls.startsWith("Foreground package: ") ||
            frame.controls.lineSequence().any {it=="Web content" || it=="Focused search field"})return null
        val page=Page(frame)
        val current=active
        if(current!=null){
            if(page.pkg!=current.pkg || current.action.frame==frame.id)return null
            if(page.fulfilled(current.key) && (!page.popup || page.rows.any {it.role=="Spinner"}))active=null
        }
        return page
    }
    fun visible(frame:SkyFrame)=page(frame)?.let {p->requests.any {p.host(it)!=null || p.inline(it)!=null}}==true
    fun matches(frame:SkyFrame):Boolean {
        if(!required)return true
        val page=page(frame) ?: return false
        return !pending && requests.all {page.fulfilled(it)}
    }
    fun next(frame:SkyFrame):SkyAction? {
        proposed=null
        val page=page(frame) ?: return null
        fun plan(request:Request,step:Step,hit:Row):SkyAction? {
            val action=page.tap(hit) ?: return null
            proposed=Pending(request,page.pkg,step,action)
            return action
        }
        val current=active
        if(current!=null){
            val request=current.key
            val options=page.buttons.filter {page.accepts(it,request)}
            val target=options.singleOrNull() ?: return null
            val titled=page.rows.any {it.role=="view" && request.named(it.label)}
            if(!titled && page.rows.any {it.role=="view" && key(it.label)!=null})return null
            val group=page.buttons.filter {it!=target && it.r>target.l && it.l<target.r &&
                (page.radio(it) && page.radio(target) || page.texts(it).any {row->option(request.field,row.label)!=null})}
            if(!page.popup && !titled && group.isEmpty())return null
            if(current.step==Step.Open && !page.checked(target))return plan(request,Step.Choose,target)
            if(current.step!=Step.Confirm && page.checked(target) && page.popup && page.radio(target) && titled &&
                page.rows.none {it.label!="cancel" && it.label!="取消" && bad.containsMatchIn(it.label)} &&
                page.buttons.any {it.label=="cancel" || it.label=="取消"}){
                val ok=page.buttons.singleOrNull {it.label=="ok" || it.label=="确定"} ?: return null
                return plan(request,Step.Confirm,ok)
            }
            return null
        }
        for(request in requests){
            if(page.fulfilled(request))continue
            val inline=page.inline(request)
            if(inline!=null && !page.checked(inline))return plan(request,Step.Choose,inline)
            val host=page.host(request) ?: continue
            return plan(request,Step.Open,host)
        }
        return null
    }
}

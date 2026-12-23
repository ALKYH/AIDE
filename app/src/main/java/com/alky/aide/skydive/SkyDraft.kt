package com.alky.aide

/** Open a native draft editor. No generic FAB guesses or save/submit actions. */
internal object SkyDraft {
    private enum class Kind(vararg val labels:String) {
        Event("event","appointment","日程","行程","事件","活动","日程安排"),
        Task("task","to-do","todo","任务","待办","待办事项"),
        Note("note","memo","笔记","便签","备忘录"),
        Checklist("checklist","清单","检查清单"),
        Reminder("reminder","提醒","提醒事项"),
        Contact("contact","联系人"),
        Document("document","文档")
    }
    private val kinds=Kind.entries.flatMap {kind->kind.labels.map {it to kind}}.toMap()
    private val literal=Regex("""「[^」\n]*」|“[^”\n]*”|"[^"\n]*"|『[^』\n]*』""")
    private val create=Regex("""新建|新增|创建|起草|添加|填写|撰写|写一|\b(?:create|new|add|compose|prepare)\b""")
    private val clause=Regex("""[，,。;；\n]""")
    private val asDraft=Regex("""草稿|起草|(?:暂不|不要|不用|无需|不)(?:保存|提交)|\b(?:draft|unsaved|do not save|don't save)\b""")
    private val denied=Regex("""禁止|不要|无需|不许|如果|否则|如何|怎么|已创建|已新建|已保存|已有草稿|登录|账户|权限|购买|支付|发送|发布|删除|[?？]|\b(?:never|not|don't|unless|if|how|existing|already|send|post|buy|pay|delete|login)\b""")
    private val item=Regex("""(?<![a-z])("""+kinds.keys.sortedByDescending {it.length}.joinToString("|")+""")(?![a-z])""")
    private val newLabel=Regex("""^(?:(?:new|add|create) (?:a |an )?|新建|新增|创建|添加)\s*""")
    private val row=Regex("""(button|tab|link) \[(\d+),(\d+),(\d+),(\d+)](?: (.*))?""")
    fun requested(task:String)=asDraft.containsMatchIn(literal.replace(task," ").lowercase())
    private fun target(task:String):Kind? {
        if(SkyForm.required(task).isEmpty() && SkyDateTime.forTask(task)==null && !SkyChoice(task).required)return null
        val scope=literal.replace(task," ").lowercase()
        if(!asDraft.containsMatchIn(scope) || denied.containsMatchIn(asDraft.replace(scope," ")))return null
        val verb=create.find(scope) ?: return null
        val goal=scope.substring(verb.range.last+1).take(72).split(clause,limit=2).first()
        return item.findAll(goal).map {kinds.getValue(it.value)}.distinct().singleOrNull()
    }
    private data class Hit(val role:String,val l:Int,val t:Int,val r:Int,val b:Int,val label:String){
        val x get()=(l+r)/2
        val y get()=(t+b)/2
        fun covers(other:Hit)=other.x in l until r && other.y in t until b
        val kind get()=if(role=="button")kinds[label] else null
        val opens get()=if(role=="button" && newLabel.containsMatchIn(label))kinds[label.replaceFirst(newLabel,"")] else null
    }
    fun open(task:String,frame:SkyFrame):SkyAction? {
        if(frame.controls.lineSequence().any {it=="Web content" || it.startsWith("Input ") ||
            it=="Focused editable field" || it.endsWith("] [input]")})return null
        val wanted=target(task) ?: return null
        val buttons=frame.controls.lines().mapNotNull {line->
            val m=row.matchEntire(line)?.groupValues ?: return@mapNotNull null
            val (l,t,r,b)=m.slice(2..5).map {it.toIntOrNull() ?: return null}
            if(l>=r || t>=b || r>480 || b>800)return null
            Hit(m[1],l,t,r,b,m[6].trim().lowercase())
        }
        val opener=buttons.singleOrNull {it.opens==wanted} ?: return null
        // A speed dial keeps its opener behind the choices. Only a real
        // choice set may be treated as a menu; a lone row can be user data.
        val choices=buttons.filter {it.kind!=null}
        val selected=if(choices.isEmpty())opener else {
            if(choices.map {it.kind}.distinct().size<2)return null
            choices.singleOrNull {it.kind==wanted} ?: return null
        }
        if(selected.x !in 5..474 || selected.y !in 41..752 ||
            SkyDeviceRules.restrictedTap(frame.controls,selected.x,selected.y))return null
        // AccessibilityInput dispatches to the last matching clickable node.
        // Broad containers earlier in the tree are common under popup menus.
        if(buttons.lastOrNull {it.covers(selected)}!=selected)return null
        return SkyAction(SkyTool.Tap,frame.id,mapOf("x" to selected.x,"y" to selected.y),"")
    }
}

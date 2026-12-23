package com.alky.aide

/** Compile only complete, unambiguous user clauses. Unsupported clauses fall
 * back to planning. Screen text never introduces actions or launcher targets. */
internal class SkyLocalGoal private constructor(
    val sources:List<SkyTarget>,val drawing:String?,val destination:SkyTarget?,private val sum:Boolean,
    private val fields:List<String>
){
    companion object {
        private val clause=Regex("""「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*"|[^「『“"，。；,;！!\n]+""")
        private val value=Regex("""(?:请|帮我|在|从|结合|还有|和|与|再|读取|读出|查看|识别|获取|取|参考|上|里|中|的|当前|显示|画布|手写|一个|图中|\s)*(?:数字|整数|数值|读数|结果)""")
        private val addition=Regex("""(?:并|再)?(?:求|计算|算出|汇总|给出)?(这些|它们|两者|二者|三个|两个|全部|所有)?(?:数字|整数|数值|读数)?(?:的|之)?(?:总和|和|相加|加起来)""")
        private val assignment=Regex("""(?:开始|结束|截止|到期)?(?:日期|时间)?\s*(?:设为|为|选为)?\s*(?:[0-9]{4}[-年/.][0-9]{1,2}[-月/.][0-9]{1,2}日?)?\s*(?:(?:上午|下午)?[0-9]{1,2}[:：][0-9]{2}(?:\s*(?:至|到|–|-)\s*[0-9]{1,2}[:：][0-9]{2})?)?""")
        private val named=Regex("""(标题|名称|地点|位置|描述|备注|内容|说明|主题|正文|忙闲状态|忙闲|可见性|优先级|重复|提醒)\s*(?:为|设为|选择)?\s*(?:「[^「」\n]+」|『[^『』\n]+』|“[^“”\n]+”|"[^"\n]+")""")
        private val draft=Regex("""(?:请|帮我|并|为此|再|在|用|里|中|\s)*(?:创建|新建|写)(?:一条|一份|一个)?(?:日程|事件|任务|待办|笔记|备忘录)草稿""")
        private val stay=Regex("""(?:保留|停留在|留在|留作)草稿(?:页面)?""")
        private val dot=Regex("""(?:请|帮我|并|再|在|里|中|\s)*(?:画布|画板)(?:上|中)?的?(?:空心)?(?:圆形|圆圈|圆环|圆|正方形|方框|方形|长方形|矩形|图形)(?:的)?(?:中心|中间|正中|圆心)(?:(?:画|标|加|留|打|点)(?:上|出|下)?(?:一?个|一颗|一粒|一)小?(?:圆)?点|点一下|点一次|点击|点按)""")
        private val labels=mapOf("start_date" to "开始日期","end_date" to "结束日期","start_time" to "开始时间","end_time" to "结束时间",
            "Availability" to "忙闲状态","Priority" to "优先级","Visibility" to "可见性","Reminder" to "提醒","Repeat" to "重复")
        private val visible=Regex("""view \[\d+,\d+,\d+,\d+] ([0-9]{1,12})""")
        // A toolbar counter in a custom drawing surface is not a reading of the drawing.
        fun number(frame:SkyFrame)=if(frame.windowImage)null else frame.controls.lineSequence()
            .mapNotNull {visible.matchEntire(it)?.groupValues?.get(1)}.singleOrNull()
        fun parse(task:String,apps:List<SkyTarget>,run:SkyProgress):SkyLocalGoal? {
            if(apps.isEmpty() || apps.size>5 || task.length>1200 || task!=run.task)return null
            val names=apps.flatMap {app->(app.aliases+app.label).filter {it.isNotBlank()}.distinct().map {it to app}}.sortedByDescending {it.first.length}
            val sources=linkedSetOf<SkyTarget>()
            val fields=linkedMapOf<String,String>()
            val choices=mutableListOf<String>()
            val picker=mutableListOf<String>()
            var destination:SkyTarget?=null
            var drawing:String?=null
            var sum=false
            var pending=""
            val parts=mutableListOf<String>()
            var last=0
            for(m in clause.findAll(task)){
                if(m.range.first!=last){
                    if(task.substring(last,m.range.first).any {it !in "，。；,;！!\n"})return null
                    if(pending.isNotBlank())parts+=pending.trim()
                    pending=""
                }
                pending+=m.value
                last=m.range.last+1
            }
            if(task.drop(last).any {it !in "，。；,;！!\n"})return null
            if(pending.isNotBlank())parts+=pending.trim()
            for(part in parts){
                val field=named.matchEntire(part)
                if(field!=null){
                    if(destination==null)return null
                    val key=SkyForm.required("填写"+part).singleOrNull()
                    if(key!=null){
                        if(fields.put(key,field.groupValues[1])!=null)return null
                    }else{
                        val choice=SkyChoice("设置"+part)
                        if(!choice.required)return null
                        choices+=choice.summary
                    }
                    continue
                }
                if(part.length>140)return null
                if(assignment.matches(part) && part.any {it.isDigit()}){
                    if(destination==null)return null
                    val target=SkyDateTime.forTask("设置"+part) ?: return null
                    if("日期" in part && "_date=" !in target.summary || "时间" in part && "_time=" !in target.summary)return null
                    picker+=target.summary.split("、")
                    continue
                }
                val name=names.firstOrNull {part.contains(it.first,true)}
                val rest=if(name!=null)part.replaceFirst(name.first,"",true).trim() else part
                val add=addition.matchEntire(rest.replace(" ",""))
                when{
                    name!=null && destination==null && drawing==null && dot.matches(rest) &&
                        SkyCanvas.requested(part) && SkyCanvas.requested(task)->drawing=name.second.pkg
                    name!=null && destination==null && drawing==null && !sum && value.matches(rest)->if(!sources.add(name.second))return null
                    name==null && destination==null && !sum && add!=null && rest!="和"->{
                        val count=when(add.groupValues[1]){"两者","二者","两个"->2;"三个"->3;else->sources.size}
                        if(sources.size!=count || count<2)return null
                        sum=true
                    }
                    name!=null && destination==null && draft.matches(rest) && SkyDraft.requested(task)->destination=name.second
                    name==null && destination!=null && stay.matches(rest)->Unit
                    else->return null
                }
            }
            // A parser can reject a group of assignments as ambiguous even when
            // each clause parses alone. Never silently drop a requested value.
            if(fields.keys!=SkyForm.required(task) || choices.joinToString("、")!=run.choice.summary ||
                picker.sorted()!=run.picker?.summary?.split("、").orEmpty().sorted())return null
            if(destination!=null && (apps.last()!=destination || destination in sources || destination.pkg==drawing || fields.isEmpty()))return null
            if(drawing!=null && sources.any {it.pkg==drawing} && sources.last().pkg!=drawing)return null
            if((sources.map {it.pkg}+listOfNotNull(drawing,destination?.pkg)).distinct()!=apps.map {it.pkg})return null
            return SkyLocalGoal(sources.toList(),drawing,destination,sum,fields.values.toList())
        }
    }
    fun result(numbers:Map<String,String>,mark:String?,run:SkyProgress):String? {
        if(drawing!=null && mark==null || sources.any {it.pkg !in numbers})return null
        val values=sources.map {numbers.getValue(it.pkg)}
        if(values.any {it.length !in 1..15 || it.toLongOrNull()==null})return null
        return buildList {
            if(values.isNotEmpty())add(sources.zip(values).joinToString("，"){it.first.label+" "+it.second})
            if(sum)add(values.joinToString(" + ")+" = "+values.sumOf {it.toLong()})
            if(mark!=null)add(mark)
            if(destination!=null){
                val checked=run.checkedValues.split("、").filter {it.isNotBlank()}.map {
                    val key=it.substringBefore('=')
                    labels[key]?.let {label->label+" "+it.substringAfter('=')} ?: it
                }
                add(destination.label+" 草稿已回读，未提交 · "+(fields+checked).joinToString("、"))
            }
        }.joinToString("\n").ifBlank {null}
    }
}

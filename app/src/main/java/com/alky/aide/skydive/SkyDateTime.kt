package com.alky.aide

import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Semantic navigation of date and time dialogs. Only an explicit absolute target
 * can start this path. Every decision is recomputed from a fresh accessibility
 * tree. Neither a dispatched tap nor an open picker proves a changed form value.
 */
internal class SkyDateTime private constructor(private val values:List<Goal>) {
    private data class Goal(val part:String,val day:LocalDate?=null,val time:LocalTime?=null)
    val summary get()=values.joinToString("、"){it.part+"="+(it.day ?: it.time)}
    companion object {
        private val months=listOf("january","february","march","april","may","june",
            "july","august","september","october","november","december")
        private val month=months.joinToString("|"){it.take(3)+"(?:"+it.drop(3)+")?"}
        private fun monthNumber(text:String)=months.indexOfFirst {it.take(3)==text.take(3)}+1
        private val dateToken=Regex("""(?<!\d)(?:(\d{4})[-./年]\s*(\d{1,2})[-./月]\s*(\d{1,2})[日号]?|(\d{1,2})\s+($month)\.?,?\s+(\d{4})|($month)\.?\s+(\d{1,2}),?\s+(\d{4}))(?!\d)""")
        private val timeToken=Regex("""(?<![\d:：])(?:(上午|下午|早上|晚上)\s*)?(\d{1,2})(?:[:：](\d{2})|[点时](半|\d{1,2}分?)?|(?=\s*[ap]m))\s*([ap]m)?(?![\d:：])""")
        private val monthHeader=Regex("""(?:([0-9]{4})年\s*([0-9]{1,2})月|($month)\.?,?\s+(\d{4}))""")
        private val literal=Regex("""「[^」\n]*」|“[^”\n]*”|"[^"\n]*"|『[^』\n]*』""")
        private val assignment=Regex("""(?:日期|时间|时刻|开始|截止|到期|date|time|start|due)\s*(?:设为|设置为|选择|选为|改为|为|是|to|is|on|at)?\s*[:：=]?\s*$""")
        private val intent=Regex("""选择|选中|设置|设为|改成|改为|调整|填写|填入|新建|创建|起草|添加|\b(?:set|choose|pick|select|change|create|add|schedule|draft|fill)\b""")
        private val range=Regex("""结束|终止|到|至|^[\s–—~-]+$|\b(?:until|to|end|ends|ending)\b""")
        private val endOnly=Regex("""(?:结束|终止|end)\s*(?:日期|时间|时间设为|date|time)?(?:为|设为|设置为|选择|at|is|to)?[\s:：]*$""")
        private val denied=Regex("""不要|不必|不能|如果|否则|禁止|如何|别选|登录|删除|发送|付款|转账|购买|预订|提交|发布|[?？]|\b(?:don't|not|never|if|unless|how|login|pay|purchase|buy|book|submit|delete|send|post)\b""")
        private val noSave=Regex("""(?:不要|不用|无需|暂不)(?:保存|提交|发送|发布)|(?:do not|don't) (?:save|send|submit|post)""")
        private val spaces=Regex("""[\s\p{Zs}]+""")
        private fun normalized(text:String)=spaces.replace(text.trim().lowercase()," ")
        private fun parseDate(m:MatchResult):LocalDate? {
            val g=m.groupValues
            return runCatching {
                when {
                    g[1].isNotEmpty()->LocalDate.of(g[1].toInt(),g[2].toInt(),g[3].toInt())
                    g[4].isNotEmpty()->LocalDate.of(g[6].toInt(),monthNumber(g[5]),g[4].toInt())
                    else->LocalDate.of(g[9].toInt(),monthNumber(g[7]),g[8].toInt())
                }
            }.getOrNull()
        }
        private fun parseTime(m:MatchResult):LocalTime? {
            val g=m.groupValues
            val period=g[1].ifBlank {g[5]}
            val h=g[2].toInt()
            if(g[1].isNotEmpty() && g[5].isNotEmpty() || period.isNotEmpty() && h !in 1..12)return null
            val hour=if(period.isEmpty())h else h%12+if(period in setOf("pm","下午","晚上"))12 else 0
            val minute=when(val v=g[3].ifBlank {g[4]}){
                ""->0
                "半"->30
                else->v.removeSuffix("分").toInt()
            }
            return if(hour in 0..23 && minute in 0..59)LocalTime.of(hour,minute) else null
        }
        fun forTask(task:String):SkyDateTime? {
            if(task.length !in 2..1200)return null
            val original=normalized(task)
            val text=literal.replace(original){m->
                if(assignment.containsMatchIn(original.take(m.range.first)))" "+m.value.drop(1).dropLast(1)+" " else " "
            }.replace(noSave," ")
            if(!intent.containsMatchIn(text) || denied.containsMatchIn(text))return null
            val dates=dateToken.findAll(text).toList()
            val times=timeToken.findAll(text).toList()
            fun unambiguous(tokens:List<MatchResult>)=tokens.size<2 || tokens.size==2 &&
                range.containsMatchIn(text.substring(tokens[0].range.last+1,tokens[1].range.first))
            if(!unambiguous(dates) || !unambiguous(times) || dates.isEmpty() && times.isEmpty())return null
            val days=dates.map {parseDate(it) ?: return null}
            val clocks=times.map {parseTime(it) ?: return null}
            if(days.size==2 && days[0]>days[1] || clocks.size==2 && clocks[0]>=clocks[1] &&
                (days.size!=2 || days[0]==days[1]))return null
            fun slot(i:Int,token:MatchResult)=if(i>0 || endOnly.containsMatchIn(text.take(token.range.first)))"end_" else "start_"
            val targets=days.mapIndexed {i,d->Goal(slot(i,dates[i])+"date",day=d)}+
                clocks.mapIndexed {i,t->Goal(slot(i,times[i])+"time",time=t)}
            if(targets.distinctBy {it.part}.size!=targets.size)return null
            return SkyDateTime(targets.sortedBy {it.part.startsWith("end_")})
        }
        private val row=Regex("""(button|view|link|tab|Selected|PickerPart) \[(\d+),(\d+),(\d+),(\d+)](?: (.*))?""")
        private val positive=setOf("ok","确定","确认","完成","设置","done","set","select")
        private val previous=setOf("previous month","go to previous month","change to previous month","上个月","上一月","上月","转到上个月")
        private val nextMonth=setOf("next month","go to next month","change to next month","下个月","下一月","下月","转到下个月")
        private val morning=setOf("am","上午")
        private val afternoon=setOf("pm","下午")
        private val dateFields=setOf("date","start date","due date","select date","choose date","pick date","日期","选择日期","开始日期","截止日期","到期日期")
        private val timeFields=setOf("time","start time","due time","select time","choose time","pick time","时间","选择时间","开始时间","截止时间","到期时间")
        private val formParts=setOf("start_date","end_date","start_time","end_time")
        private val inputs=setOf("hour_input","minute_input")
        private val hourParts=setOf("hour","hours","material_hour_tv","timepicker_hour")
        private val minuteParts=setOf("minute","minutes","material_minute_tv","timepicker_minute")
        private val numeric=Regex("""\d{1,2}""")
        private val truncated=Regex("""^(?:(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*,?\s+|星期[一二三四五六日]\s*)?""")
    }

    private data class Box(val l:Int,val t:Int,val r:Int,val b:Int){
        val x get()=(l+r)/2
        val y get()=(t+b)/2
        fun covers(other:Box)=other.x in l until r && other.y in t until b
    }
    private class Item(val role:String,val box:Box,raw:String) {
        val text=normalized(raw).removeSuffix(" (checked)").removeSuffix(" (unchecked)").removeSuffix(" (selected)")
        var selected=raw.endsWith(" (checked)") || raw.endsWith(" (selected)")
        var part=""
        val day by lazy {dateToken.find(text)?.let {parseDate(it)}}
        val clock by lazy {timeToken.find(text)?.let {parseTime(it)}}
        val number=text.takeIf {numeric.matches(it)}?.toInt()
        val plainDay by lazy {
            val value=text.replaceFirst(truncated,"")
            dateToken.matches(value)
        }
    }

    private class Page(val frame:SkyFrame) {
        val items=buildList<Item> {
            val selected=mutableSetOf<Box>()
            val parts=mutableMapOf<Box,String>()
            for(line in frame.controls.lineSequence()){
                val fields=row.matchEntire(line)?.groupValues ?: continue
                val (l,t,r,b)=fields.slice(2..5).map {it.toIntOrNull() ?: -1}
                if(l<0 || t<0 || l>=r || t>=b || r>480 || b>800)continue
                val box=Box(l,t,r,b)
                when(fields[1]){
                    "Selected"->selected+=box
                    "PickerPart"->parts[box]=fields[6].substringAfterLast('/').lowercase()
                    else->add(Item(fields[1],box,fields[6]))
                }
            }
            for(item in this){
                if(item.box in selected)item.selected=true
                item.part=parts[item.box].orEmpty()
            }
        }
        val buttons=items.filter {it.role=="button"}
        val ok=buttons.singleOrNull {it.text in positive}
        val material=ok?.part=="material_timepicker_ok_button" && buttons.singleOrNull {it.part=="material_timepicker_cancel_button"}!=null
        val typing=items.any {it.part in inputs}
        // Material overlays the active EditText with a checked chip of exactly
        // the same size. The chip's description is not a second text editor.
        val numericInputs=buttons.filter {it.part in inputs && (it.number!=null || it.text=="[input]")}
        val days by lazy {buttons.filter {it.day!=null && it.clock==null}}
        val monthButtons=buttons.filter {it.text in previous || it.text in nextMonth}
        // A draft editor can also expose a Cancel/Done toolbar. Its submit
        // action is never a date/time picker confirmation.
        val popup=ok!=null && buttons.any {it.text=="cancel" || it.text=="取消"} &&
            items.none {it.part in formParts} && frame.controls.lineSequence().none {it.startsWith("Input [")}
        val hour=items.singleOrNull {it.part in hourParts && it.number!=null}
        val minute=items.singleOrNull {it.part in minuteParts && it.number!=null}
        val calendar by lazy {
            val obvious=monthButtons.isNotEmpty() || items.any {it.part.startsWith("date_picker_header")}
            obvious || popup && days.size>=12
        }
        val dial by lazy {
            typing || hour!=null && minute!=null || popup && buttons.count {it.number!=null}>=10 &&
                (items.any {it.text in morning+afternoon} || items.any {it.text==":"})
        }
        val picker get()=calendar || dial
        fun tap(item:Item?):SkyAction? {
            val spot=item?.box ?: return null
            if(spot.x !in 5..474 || spot.y !in 41..752 || SkyDeviceRules.restrictedTap(frame.controls,spot.x,spot.y))return null
            val target=items.lastOrNull {it.role!="view" && it.box.covers(spot)} ?: return null
            if(target.role!="button" || target!==item && (item.role!="view" || target.text.isNotBlank()))return null
            if(items.any {it.role=="button" && it!==target && it.text.isNotBlank() && it.box.covers(spot)})return null
            return SkyAction(SkyTool.Tap,frame.id,mapOf("x" to spot.x,"y" to spot.y),"")
        }

        fun month():YearMonth? {
            val headers=items.mapNotNull {item->
                val g=monthHeader.matchEntire(item.text)?.groupValues ?: return@mapNotNull null
                val month=g[2].toIntOrNull() ?: monthNumber(g[3])
                if(month !in 1..12)return@mapNotNull null
                YearMonth.of(g[1].ifEmpty {g[4]}.toInt(),month)
            }.distinct()
            if(headers.isNotEmpty())return headers.singleOrNull()
            return days.mapNotNull {it.day?.let(YearMonth::from)}.distinct().singleOrNull()
        }
        fun selectDay(date:LocalDate):SkyAction? {
            val visible=month() ?: return null
            val delta=ChronoUnit.MONTHS.between(visible,YearMonth.from(date))
            if(delta!=0L){
                if(delta !in -24L..24L)return null
                val options=if(delta>0)nextMonth else previous
                return tap(monthButtons.singleOrNull {it.text in options})
            }
            if(popup && items.any {it.part in setOf("date_picker_header_date","mtrl_picker_header_selection_text") && it.day==date})
                return tap(ok)
            val day=if(days.isNotEmpty())days.singleOrNull {it.day==date} else {
                if(buttons.count {(it.number ?: 0) in 1..31}<10)return null
                buttons.singleOrNull {it.number==date.dayOfMonth}
            } ?: return null
            if(day.selected)
                return if(popup)tap(ok) else null
            return tap(day)
        }
        private fun enter(field:Item,target:Int):SkyAction? {
            if(field.part !in inputs || field.number==null && field.text!="[input]")return null
            if(!field.selected)return tap(field)
            if(numericInputs.count {it.selected}!=1)return null
            return SkyAction(SkyTool.Type,frame.id,emptyMap(),target.toString().padStart(2,'0'))
        }
        fun selectTime(time:LocalTime):SkyAction? {
            if(!popup || typing && !material)return null
            val am=buttons.singleOrNull {it.text in morning}
            val pm=buttons.singleOrNull {it.text in afternoon}
            if(am!=null || pm!=null){
                if(am==null || pm==null || am.selected && pm.selected)return null
                val period=if(time.hour<12)am else pm
                if(!period.selected)return tap(period)
            }
            val wanted=if(am==null)time.hour else (time.hour+11)%12+1
            if(typing){
                // Only the picker-specific numeric fields can be overwritten.
                // Unknown editors, ambiguous focus and non-numeric values stop.
                val h=numericInputs.singleOrNull {it.part=="hour_input"} ?: return null
                val m=numericInputs.singleOrNull {it.part=="minute_input"} ?: return null
                if(h.box.r>m.box.l || maxOf(h.box.t,m.box.t)>=minOf(h.box.b,m.box.b))return null
                return when {
                    h.number!=wanted->enter(h,wanted)
                    m.number!=time.minute->enter(m,time.minute)
                    else->tap(ok)
                }
            }
            val header=buttons.filter {it.number!=null}.sortedBy {it.box.t}.take(2).sortedBy {it.box.l}
            val hour=hour ?: header.getOrNull(0) ?: return null
            val minute=minute ?: header.getOrNull(1) ?: return null
            if(hour===minute || hour.box.r>minute.box.l || maxOf(hour.box.t,minute.box.t)>=minOf(hour.box.b,minute.box.b))return null
            val cells=buttons.filter {it.number!=null && it.box.t>=maxOf(hour.box.b,minute.box.b)}
            val values=cells.mapNotNull {it.number}.toSet()
            val minutes=values.size>=10 && (25..55 step 5).all {it in values}
            val hours=values.size>=10 && (1..11).all {it in values}
            // Avoid an extra trip around the dial when only 5-minute
            // increments are exposed. Never interpolate a coordinate.
            if(material && minute.number!=time.minute && time.minute%5!=0 && (!minutes || time.minute !in values))
                return tap(buttons.singleOrNull {it.part=="material_timepicker_mode_button"})
            return when {
                hour.number!=wanted->if(hours)tap(cells.singleOrNull {it.number==wanted}) else tap(hour)
                minute.number!=time.minute->if(minutes)tap(cells.singleOrNull {it.number==time.minute}) else tap(minute)
                else->tap(ok)
            }
        }
    }

    private var active:Goal?=null
    private var pendingEdit:Pair<String,Int>?=null
    // Start and end editors may render identically, including the same
    // default value and focused input. Treat them as distinct operations.
    private data class Sent(val part:String?,val state:Int,val coordinates:Map<String,Int>)
    private val dispatched=mutableSetOf<Sent>()
    private var packageLine:String?=null

    /** Called only after dispatch, so expired preflight tickets are retryable. */
    fun record(action:SkyAction,before:SkyFrame) {
        if(action.frame!=before.id || action.op!=SkyTool.Tap && action.op!=SkyTool.Type)return
        val screen=Page(before)
        pendingEdit=if(action.op==SkyTool.Type){
            val field=screen.numericInputs.singleOrNull {it.selected} ?: return
            field.part to (action.text.toIntOrNull() ?: return)
        }else null
        if(!screen.picker)active=values.firstOrNull {!screen.verified(it)}
        packageLine=before.controls.substringBefore('\n')
        dispatched+=Sent(active?.part,before.controls.hashCode(),action.coordinates)
    }
    private fun page(frame:SkyFrame):Page? {
        if(packageLine!=null && frame.controls.substringBefore('\n')!=packageLine ||
            frame.controls.lineSequence().any {it=="Web content" || it=="Focused search field"} ||
            sensitiveLabel.containsMatchIn(frame.controls))return null
        return Page(frame)
    }

    private fun Page.field(goal:Goal):Item? {
        val marked=items.filter {it.part==goal.part}
        if(marked.isNotEmpty())return marked.singleOrNull()
        if(goal.part.startsWith("end_"))return null
        val candidates=if(goal.day!=null)items.filter {it.plainDay} else items.filter {timeToken.matches(it.text)}
        if(candidates.isNotEmpty())return candidates.singleOrNull()?.takeUnless {it.part.startsWith("end_")}
        val labels=if(goal.day!=null)dateFields else timeFields
        return buttons.singleOrNull {it.text in labels}
    }
    private fun Page.verified(goal:Goal):Boolean {
        val field=field(goal) ?: return false
        return if(goal.day!=null)field.day==goal.day else field.clock==goal.time
    }
    fun inPicker(frame:SkyFrame)=page(frame)?.picker==true
    fun matches(frame:SkyFrame):Boolean {
        val screen=page(frame) ?: return false
        return !screen.picker && values.all {screen.verified(it)}
    }
    fun next(frame:SkyFrame):SkyAction? {
        val screen=page(frame) ?: return null
        pendingEdit?.let {(part,value)->
            if(screen.numericInputs.singleOrNull {it.part==part}?.number!=value)return null
        }
        val slot=if(screen.picker)active else values.firstOrNull {!screen.verified(it)}
        val action=with(screen){
            when {
                calendar && dial->null
                calendar->(active?.day ?: values.mapNotNull {it.day}.singleOrNull())?.let {selectDay(it)}
                dial->(active?.time ?: values.mapNotNull {it.time}.singleOrNull())?.let {selectTime(it)}
                else->slot?.let {tap(field(it))}
            }
        } ?: return null
        return action.takeUnless {Sent(slot?.part,frame.controls.hashCode(),it.coordinates) in dispatched}
    }
}

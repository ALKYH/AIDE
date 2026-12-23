package com.alky.aide

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Read one native list. Dispatch stays in the normal guarded plan executor.
 * A successful scan only identifies a place to resume the task; the final
 * answer is still checked against a fresh observation.
 */
internal class SkyListScan private constructor(
    private val foreground:String,
    private val section:String?,
    private val viewport:SkyBrowse.Region,
    private val targets:List<String>,
    private val throughEnd:Boolean
) {
    companion object {
        // Yield back to the planner on an endless feed. Never retain raw pages,
        // screenshots or frame tickets for loop detection.
        private const val batchSize=256
        private val find=Regex("""找出|找到|查找|定位|找一下|列出|筛选|\b(?:find|locate|list)\b""",RegexOption.IGNORE_CASE)
        private val quoted=Regex("""(?:「[^」\r\n]{1,80}」|“[^”\r\n]{1,80}”|"[^"\r\n]{1,80}")""")
        private val identifier=Regex("""(?:[A-Za-z0-9_]+[-.])+\d[A-Za-z0-9_-]*(?:\.[A-Za-z0-9_-]+)*|(?<!\d)\d{3,}(?!\d)""")
        private val nextClause=Regex("""然后|接着|随后|再到|切换到|再打开|[。；;\n]|\bthen\b""",RegexOption.IGNORE_CASE)
        private val enumerate=Regex("""所有|全部|开头|前缀|结尾|逐项|\b(?:all|every|prefix|starting with)\b""",RegexOption.IGNORE_CASE)
        private val row=Regex("""(?:button|view) \[(\d+),(\d+),(\d+),(\d+)] (.+)""")
        private val loading=Regex("""(?:正在)?加载(?:中|更多)?[. …]*|loading(?: more)?[. …]*""",RegexOption.IGNORE_CASE)
        private val whitespace=Regex("""[\s\p{Zs}]+""")
        private val waits=longArrayOf(110,250,550,1000)

        private fun eligible(frame:SkyFrame)=frame.controls.startsWith("Foreground package: ") &&
            frame.controls.lineSequence().none {
                it=="Web content" || it=="Focused editable field" || it=="Focused search field" || it=="Occupied search field"
            }

        /** Extract only the user's lookup literals from the first part of a task.
         * Leave requests for a search box, links or a different app to planning. */
        fun forTask(task:String,frame:SkyFrame):SkyListScan? {
            val clause=nextClause.split(task,2).first()
            if(!SkyBrowse.browsing(clause) || !eligible(frame))return null
            val end=SkyBrowse.untilEnd(clause)
            val lookup=find.find(clause)
            if(!end && lookup==null)return null
            if(!end && SkyPlan.isSearch(clause) &&
                (SkyPlan.navigationTap(frame,"Search")!=null || SkyPlan.navigationTap(frame,"Find")!=null))return null
            val query=if(lookup==null)"" else clause.substring(lookup.range.last+1)
            val literals=quoted.findAll(query).map {it.value.drop(1).dropLast(1).trim()}
                .distinct().toList().ifEmpty {identifier.findAll(query).map {it.value}.distinct().toList()}
            return create(frame,literals,end || literals.isNotEmpty() && enumerate.containsMatchIn(query))
        }

        fun forTarget(task:String,frame:SkyFrame,target:String):SkyListScan? {
            if(!eligible(frame) || !SkyBrowse.browsing(task) || !task.contains(target,true))return null
            return create(frame,listOf(target),false)
        }

        private fun create(frame:SkyFrame,targets:List<String>,end:Boolean):SkyListScan? {
            if(!end && targets.isEmpty() || targets.size>6 ||
                targets.any {it.isBlank() || it.length>80 || sensitiveLabel.containsMatchIn(it)})return null
            val area=SkyBrowse.region(frame) ?: return null
            if(area.flags==null || !area.accepts("down"))return null
            return SkyListScan(frame.controls.substringBefore('\n'),SkyBrowse.sections(frame)?.active,area,targets,end)
                .takeIf {it.rows(frame,area).isNotEmpty()}
        }
    }

    private fun rows(frame:SkyFrame,area:SkyBrowse.Region):List<String> = frame.controls.lineSequence().mapNotNull {line->
        val fields=row.matchEntire(line)?.groupValues ?: return@mapNotNull null
        val (l,t,r,b)=fields.slice(1..4).map {it.toIntOrNull() ?: return@mapNotNull null}
        if(l>=area.r || r<=area.l || t>=area.b || b<=area.t)return@mapNotNull null
        val label=fields[5].trim().replace(whitespace," ")
        label.takeIf {it.isNotEmpty() && "[input]" !in it && !sensitiveLabel.containsMatchIn(it)}
    }.toList()

    private fun sameViewport(area:SkyBrowse.Region):Boolean {
        val width=minOf(area.r,viewport.r)-maxOf(area.l,viewport.l)
        val height=minOf(area.b,viewport.b)-maxOf(area.t,viewport.t)
        return area.flags!=null && area.list==viewport.list && width>0 && height>0 &&
            width*height*3>=maxOf(viewport.size,area.size)*2
    }

    suspend fun run(
        current:()->SkyFrame,
        forward:suspend ()->Boolean,
        refresh:suspend (Long)->Unit,
        remember:(String)->Unit
    ):Boolean {
        val remaining=targets.toMutableSet()
        val seen=mutableSetOf<Int>()
        val pinned=mutableSetOf<String>()
        var endPage:Int?=null
        var waitsUsed=0
        var uncertain=false
        while(true){
            currentCoroutineContext().ensureActive()
            val frame=current()
            if(!eligible(frame) || frame.controls.substringBefore('\n')!=foreground ||
                SkyBrowse.sections(frame)?.active!=section)return false
            val area=SkyBrowse.region(frame)
            if(area!=null && !sameViewport(area))return false
            val labels=if(area==null)emptyList() else rows(frame,area)
            val hash=labels.hashCode()
            val busy=labels.isEmpty() || labels.any {loading.matches(it)}
            if(!busy){
                for(label in labels){
                    for(term in targets){
                        val index=label.indexOf(term,ignoreCase=true)
                        if(index<0 || term.last().isDigit() && label.getOrNull(index+term.length)?.isDigit()==true ||
                            term.first().isDigit() && label.getOrNull(index-1)?.isDigit()==true)continue
                        remaining.remove(term)
                        // Reserve a slot for each as-yet unseen lookup term.
                        if(pinned.size<6-remaining.size && pinned.add(label))remember(label)
                    }
                }
                if(!throughEnd && remaining.isEmpty())return true
                if(area!=null && !area.accepts("down") && area.accepts("up")){
                    // A paginated feed can temporarily stop advertising forward
                    // scroll before its next page arrives. Confirm on a fresh read.
                    if(endPage==hash)return remaining.isEmpty()
                    endPage=hash
                    if(waitsUsed++>waits.size)return false
                    refresh(300L)
                    continue
                }
            }
            endPage=null
            // Ignore coordinate-only movement, sticky chrome and reused tickets.
            // Never retry a dispatched gesture whose effect is still unknown.
            if(busy || hash in seen || uncertain){
                val wait=waits.getOrNull(waitsUsed++) ?: return false
                refresh(wait)
                uncertain=false
                continue
            }
            if(seen.size>=batchSize)return false
            seen+=hash
            waitsUsed=0
            uncertain=!forward()
        }
    }
}

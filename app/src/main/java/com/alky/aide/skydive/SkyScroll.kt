package com.alky.aide

import kotlin.math.abs

// The platform's generic FORWARD/BACKWARD actions can also change a control's
// value or page horizontally. Map them to a vertical scroll only for lists.
internal object SkyScroll {
    // A RecyclerView may settle by a few logical pixels between the last
    // observation and a semantic scroll. Tolerate vertical drift only inside
    // that exact list. All row text, roles, ordering and chrome must match.
    private val listBounds=Regex("""Scrollable \[(\d+),(\d+),(\d+),(\d+)]#list(?:#down)?(?:#up)?""")
    private val row=Regex("""(view|button) \[(\d+),(\d+),(\d+),(\d+)] (.*)""")
    fun settling(before:String,now:String,x:Int,y:Int):Boolean {
        val a=before.lines()
        val b=now.lines()
        if(a.size!=b.size)return false
        val list=a.singleOrNull {it.startsWith("Scrollable ")} ?: return false
        val (l,t,r,end)=listBounds.matchEntire(list)?.groupValues?.drop(1)?.map {it.toIntOrNull() ?: return false} ?: return false
        if(x !in l until r || y !in t until end)return false
        return a.indices.all {i->
            if(a[i]==b[i])return@all true
            val old=row.matchEntire(a[i])?.groupValues ?: return false
            val new=row.matchEntire(b[i])?.groupValues ?: return false
            if(old[1]!=new[1] || old[2]!=new[2] || old[4]!=new[4] || old[6]!=new[6])return false
            for(index in listOf(3,5)){
                val first=old[index].toIntOrNull() ?: return false
                val last=new[index].toIntOrNull() ?: return false
                if(first !in t..end || last !in t..end || abs(last-first)>5)return false
            }
            true
        }
    }
    // Some custom lists never publish scrolled events. Use a bounded
    // fallback, then rely on normal read-back and the next input guard.
    fun waitMillis(elapsed:Long,quiet:Long?):Long {
        // A first scroll event may arrive before the fling starts and some
        // widgets coalesce intermediate events. Don't read mid-animation.
        val remaining=maxOf(355L-elapsed,if(quiet==null)0L else 75L-quiet)
        return minOf(remaining,650L-elapsed).coerceAtLeast(0)
    }
    enum class Move { Up, Down, Left, Right, Forward, Backward }
    data class Target(val parent:Int,val moves:Set<Move>)
    data class Choice(val index:Int,val move:Move)

    fun moves(widget:String,rows:Int?,columns:Int?,width:Int,height:Int,actions:Set<Move>):Set<Move> {
        val kind=widget.substringAfterLast('.')
        if(kind.endsWith("Picker") || kind.endsWith("SeekBar") || kind.endsWith("Slider") ||
            kind.endsWith("RatingBar") || kind.endsWith("Spinner"))return emptySet()
        val directions=actions.filterTo(mutableSetOf()){it!=Move.Forward && it!=Move.Backward}
        if(directions.isNotEmpty())return directions
        if(actions.isEmpty() || kind.contains("Horizontal") || kind.contains("Pager") || rows==1)return emptySet()
        val vertical=when {
            kind.endsWith("ScrollView") || kind=="ListView" || kind=="GridView"->true
            columns==1->true
            rows!=null && rows>1 && columns!=null && columns>1->rows>columns && height>width
            else->(kind.endsWith("RecyclerView") || kind=="View" && rows!=null) && height>width
        }
        return if(vertical)actions else emptySet()
    }

    fun vertical(moves:Set<Move>)=moves.any {it!=Move.Left && it!=Move.Right}

    // Hits are collected in tree order at the gesture origin. A single chain
    // lets the nearest capable ancestor handle the gesture. Overlapping sibling
    // lists are ambiguous regardless of their size or traversal order.
    fun choose(targets:List<Target>,dx:Int,dy:Int):Choice? {
        if(abs(dx)==abs(dy) || targets.indices.any {targets[it].parent!=it-1})return null
        val direction=if(abs(dy)>abs(dx)){
            if(dy<0)Move.Down else Move.Up
        }else if(dx<0)Move.Right else Move.Left
        val alternative=when(direction){
            Move.Down->Move.Forward
            Move.Up->Move.Backward
            else->null
        }
        for(index in targets.indices.reversed()){
            val moves=targets[index].moves
            if(direction in moves)return Choice(index,direction)
            if(alternative!=null && alternative in moves)return Choice(index,alternative)
        }
        return null
    }
}

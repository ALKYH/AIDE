package com.alky.aide

import kotlin.math.abs

// The platform's generic FORWARD/BACKWARD actions can also change a control's
// value or page horizontally. Map them to a vertical scroll only for lists.
internal object SkyScroll {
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
